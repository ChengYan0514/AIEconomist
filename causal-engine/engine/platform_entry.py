"""Paperflow adapter: original algorithms, isolated paths, verified checkpoints, no DB access."""
from __future__ import annotations
import argparse
import csv
import hashlib
import json
import shutil
from pathlib import Path

if __name__ == "__main__" and not __package__:
    import sys

    sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
    __package__ = "engine"

import pandas as pd
import yaml

from .provider_compat import resolve_chat_compat, resolve_embedding_compat
from .run_files import ALGORITHM_REVISION, atomic_json, sha
from .scripts import deal_delete, deal_with, map as stw_map, run_stage0, run_stage1, stage0_1, stage0_2, stage0_34
from .scripts.common import parse_json_content, read_jsonl
from .task import CallBudget, TaskContext

ENGINE = Path(__file__).resolve().parent

STAGE_OUTPUTS = {
    "PREPARE": ("raw", "cleaned", "stage0_input"),
    "STAGE0": ("stage0_output",),
    "STAGE1": ("stage1_input", "stage1_output"),
    "NORMALIZE": ("final_claims.csv",),
    "MAP": ("mapped_results.csv",),
}
CLAIM_COLUMNS = (
    "paper_id", "claim", "cause", "effect", "type_of_relationship", "sign_of_impact",
    "is_main_contribution", "statistical_significance", "causal_inference_method",
    "sources_of_exogenous_variation", "level_of_tentativeness", "evidence_method_other_description", "evidence",
)
STALE_RESUME_ITEMS = (
    ".checkpoints", "profile.json", "result.json",
    *(item for outputs in STAGE_OUTPUTS.values() for item in outputs),
)


def clean_text(value):
    if value is None:
        return None
    text = str(value).strip()
    return None if text == '' else text


def parse_bool(value):
    text = clean_text(value)
    if text is None:
        return None
    low = text.lower()
    if low in {'true', 't', '1', 'yes', 'y'}:
        return True
    if low in {'false', 'f', '0', 'no', 'n'}:
        return False
    return None


def parse_float(value):
    text = clean_text(value)
    if text is None:
        return None
    try:
        return float(text)
    except ValueError:
        return None


def build_claim_hash(cause_value: str, effect_value: str) -> str:
    normalized = f'{cause_value.strip().lower()}||{effect_value.strip().lower()}'
    return hashlib.md5(normalized.encode('utf-8')).hexdigest()


def _clamp(value: str | None, limit: int) -> str | None:
    if value is None:
        return None
    return value[:limit] if len(value) > limit else value


def prepare_config(source, root):
    cfg = yaml.safe_load(Path(source).read_text(encoding='utf-8'))
    for kind, model in cfg['models'].items():
        model.pop('api_key', None)
        model['api_key_env'] = 'CAUSAL_CHAT_API_KEY' if kind == 'chat' else 'CAUSAL_EMBEDDING_API_KEY'
        model['request_timeout'] = float(model.get('request_timeout', 600))
    chat_cfg = cfg['models'].setdefault('chat', {})
    if 'compat' not in chat_cfg:
        chat_cfg['compat'] = resolve_chat_compat(str(chat_cfg.get('base_url') or ''), str(chat_cfg.get('model') or ''))
    emb_cfg = cfg['models'].setdefault('embedding', {})
    if 'compat' not in emb_cfg:
        emb_cfg['compat'] = resolve_embedding_compat(str(emb_cfg.get('base_url') or ''), str(emb_cfg.get('model') or ''))
    cfg['io']['project_root'] = str(root)
    cfg['deal_with'].update(input_dir=str(root/'raw'), output_dir=str(root/'cleaned'), delete_dir=str(root/'cleaned/delete'))
    cfg['deal_delete'].update(input_dir=str(root/'raw'), delete_file=str(root/'cleaned/delete/delete_no_title.csv'),
        output_csv=str(root/'cleaned/delete/cleaned/delete_no_title.csv'), txt_output_dir=str(root/'stage1_input/delete_no_title'))
    cfg['stage0_prepare'].update(input_dir=str(root/'cleaned'), output_dir=str(root/'stage0_input'))
    cfg['stage0'].update(input_json_path=str(root/'stage0_input/block_batch_input/*.json'), output_dir=str(root/'stage0_output'))
    cfg['stage1_prepare'].update(stage0_outputs_path=str(root/'stage0_output/stage0_outputs.jsonl'),
        csv_path=str(root/'cleaned/block_batch_input.csv'), output_base=str(root/'stage1_input'))
    cfg['stage1'].update(input_dir=str(root/'stage1_input'), output_dir=str(root/'stage1_output'))
    cfg['stage0_34'].update(input_jsonl=str(root/'stage1_output/stage1_outputs.jsonl'), output_csv=str(root/'final_claims.csv'))
    cfg['map'].update(causal_data_path=str(root/'final_claims.csv'), standard_terms_path=str(ENGINE/'scripts/stw_labels.csv'), output_path=str(root/'mapped_results.csv'))
    emb_batch_cap = emb_cfg.get('compat', {}).get('max_batch_size')
    if emb_batch_cap and int(cfg['map'].get('batch_size', 20)) > int(emb_batch_cap):
        cfg['map']['batch_size'] = int(emb_batch_cap)
    for stage in ['stage0', 'stage1']:
        for key in ['system_prompt_file', 'response_schema_file']:
            cfg[stage][key] = str(ENGINE / cfg[stage][key])
    return cfg


def execution_hash(source, mode):
    cfg = yaml.safe_load(Path(source).read_text(encoding='utf-8'))
    for model in cfg.get('models', {}).values():
        model.pop('api_key', None)
    files = [*sorted((ENGINE/'scripts').glob('*.py')), *sorted((ENGINE/'prompts').glob('*')),
             *sorted((ENGINE/'schemas').glob('*')), ENGINE/'scripts/stw_labels.csv',
             *sorted(ENGINE.glob('*.py'))]
    inputs = {str(p.relative_to(ENGINE)): sha(p) for p in files if p.is_file()}
    version = {'revision': ALGORITHM_REVISION, 'config': cfg, 'mode': mode, 'files': inputs}
    return hashlib.sha256(json.dumps(version, sort_keys=True, ensure_ascii=False).encode()).hexdigest()


def validate_responses(root, stage):
    raw = root/f'{stage}_output/{stage}_raw_responses.jsonl'
    requests = root/f'{stage}_output/{stage}_requests.jsonl'
    rows = read_jsonl(raw, strict=True)
    reqs = read_jsonl(requests, strict=True)
    if len(rows) != len(reqs) or {r['custom_id'] for r in rows} != {r['custom_id'] for r in reqs}:
        raise RuntimeError(f'{stage}: incomplete model responses')
    failed = [row for row in rows if row.get('status') != 'ok']
    if failed:
        detail = str(failed[0].get('parse_error') or '').strip()
        if detail.startswith(('MODEL_', 'TASK_CANCELLED')):
            raise RuntimeError(detail)
        suffix = f' ({detail[:240]})' if detail else ''
        raise RuntimeError(f'{stage}: model request failed{suffix}; see raw responses')
    for row in rows:
        value = parse_json_content(row['response_content'])
        if stage == 'stage0' and not isinstance(value, list):
            raise ValueError('Invalid Stage 0 payload')
        if stage == 'stage1' and (not isinstance(value, dict) or not isinstance(value.get('edges'), list)):
            raise ValueError('Invalid Stage 1 payload')


def publication_rows(path, work, mode):
    rows, seen, collisions = [], set(), 0
    with Path(path).open(encoding='utf-8-sig', newline='') as f:
        for raw in csv.DictReader(f):
            if clean_text(raw.get('paper_id')) != work:
                raise ValueError('Result Work is outside task scope')
            cause, effect = clean_text(raw.get('cause')), clean_text(raw.get('effect'))
            if not cause or not effect:
                raise ValueError('Missing cause or effect')
            cc = _clamp(clean_text(raw.get('cause_standard')) if mode == 'STANDARDIZED' else cause, 255)
            ce = _clamp(clean_text(raw.get('effect_standard')) if mode == 'STANDARDIZED' else effect, 255)
            if not cc or not ce:
                raise ValueError('Missing standard variables')
            row = {k: clean_text(v) for k, v in raw.items()}
            claim_text = row.get('claim') or f'{cause} -> {effect}'
            row.update(
                paper_id=work,
                claim=claim_text,
                cause=cause,
                effect=effect,
                claim_cause=cc,
                claim_effect=ce,
                claim_hash=build_claim_hash(cc, ce),
                sign_of_impact=_clamp(stage0_34.normalize_sign(row.get('sign_of_impact')) or 'ambiguous', 50),
                type_of_relationship=_clamp(row.get('type_of_relationship') or 'other', 100),
                causal_inference_method=_clamp(row.get('causal_inference_method') or 'Do not know', 100),
                evidence=row.get('evidence') or claim_text,
                level_of_tentativeness=_clamp(row.get('level_of_tentativeness'), 50),
                statistical_significance=_clamp(row.get('statistical_significance'), 100),
                is_main_contribution=bool(parse_bool(raw.get('is_main_contribution'))),
                cause_score=parse_float(raw.get('cause_score')),
                effect_score=parse_float(raw.get('effect_score')),
            )
            key = (work, cause, effect)
            collisions += key in seen
            seen.add(key)
            rows.append(row)
    return rows, collisions


def clear_outputs(root, items):
    for item in items:
        target = root / item
        if target.is_dir():
            shutil.rmtree(target)
        else:
            target.unlink(missing_ok=True)


def execute(source, root, work, mode="PR_COMPAT", max_calls=2000, client_factory=None,
            secrets=None, cancel=None):
    root = Path(root).resolve()
    root.mkdir(parents=True, exist_ok=True)
    if not work or any(ch not in 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789._:-' for ch in work):
        raise ValueError('Unsafe Work ID')

    cfg = prepare_config(source, root)
    budget = CallBudget(max_calls, root, int(cfg["map"].get("warmup_max_calls", 2000)), cancel)
    fingerprint = execution_hash(source, mode)
    profile = root / "profile.json"
    input_hash = sha(root / "input.csv")
    if profile.exists():
        previous = json.loads(profile.read_text())
        if previous.get("executionHash") != fingerprint or previous.get("inputCsvHash") != input_hash:
            clear_outputs(root, STALE_RESUME_ITEMS)
    atomic_json(profile, {"executionHash": fingerprint, "inputCsvHash": input_hash,
                          "algorithmRevision": ALGORITHM_REVISION})
    task = TaskContext(cfg, root, budget, client_factory, secrets)
    try:
        return run_stages(task, Path(source), work, mode, fingerprint)
    finally:
        task.close()


def run_stages(task, config, work, mode, fingerprint):
    cfg, root, budget = task.config, task.root, task.budget

    def step(name, action):
        budget.check_cancel()
        atomic_json(root / "progress.json", {"phase": name})
        checkpoint = root / ".checkpoints" / f"{name}.json"
        if checkpoint.exists():
            record = json.loads(checkpoint.read_text())
            valid = all((root / item).is_file() and sha(root / item) == digest
                        for item, digest in record["files"].items())
            if record["executionHash"] != fingerprint or not valid:
                raise RuntimeError(f"CHECKPOINT_CHANGED: {name}")
            return
        clear_outputs(root, STAGE_OUTPUTS[name])
        action()
        budget.check_cancel()
        files = {}
        for item in STAGE_OUTPUTS[name]:
            path = root / item
            for output in ([path] if path.is_file() else path.rglob("*")):
                if output.is_file():
                    files[str(output.relative_to(root))] = sha(output)
        atomic_json(checkpoint, {"executionHash": fingerprint, "files": files})

    def prepare():
        raw = root / "raw"
        raw.mkdir()
        shutil.copyfile(root / "input.csv", raw / "block_batch_input.csv")
        deal_with.run(str(raw), str(root / "cleaned"), str(root / "cleaned/delete"))
        stage0_1.run(str(root / "cleaned"), str(root / "stage0_input"))

    def stage0():
        if any((root / "stage0_input").rglob("*.json")):
            kind = cfg["pipeline"]["stage0"]["model_type"]
            run_stage0.run(config, client=task.client(kind), cfg=cfg)
            validate_responses(root, "stage0")
        else:
            output = root / "stage0_output"
            output.mkdir()
            for name in ("stage0_requests.jsonl", "stage0_raw_responses.jsonl", "stage0_outputs.jsonl"):
                (output / name).touch()

    def stage1():
        stage = cfg["stage1_prepare"]
        stage0_2.run(stage["stage0_outputs_path"], stage["csv_path"], stage["output_base"],
                     stage.get("max_papers", 15000))
        deal_delete.run(config, cfg)
        texts = list((root / "stage1_input").rglob("*.txt"))
        if not texts or any(p.stem != work for p in texts):
            raise ValueError("No valid Stage 1 text or out-of-scope input")
        kind = cfg["pipeline"]["stage1"]["model_type"]
        run_stage1.run(config, client=task.client(kind), cfg=cfg)
        validate_responses(root, "stage1")

    def normalize():
        stage = cfg["stage0_34"]
        data = read_jsonl(Path(stage["input_jsonl"]), strict=True)
        if any(row.get("edges") for row in data):
            kind = cfg["pipeline"]["stage0_34"]["model_type"]
            stage0_34.run_stage0_34(stage["input_jsonl"], stage["output_csv"], stage,
                                   task.client(kind), cfg["models"][kind]["model"])
        else:
            with (root / "final_claims.csv").open("w", newline="") as output:
                csv.writer(output).writerow(CLAIM_COLUMNS)

    def mapping():
        df = pd.read_csv(root / "final_claims.csv", dtype=str, keep_default_na=False)
        if mode == "STANDARDIZED" and not df.empty:
            stw_map.run(task)
        else:
            for column in ("cause_standard", "cause_score", "effect_standard", "effect_score"):
                if column not in df.columns:
                    df[column] = ""
            df.to_csv(root / "mapped_results.csv", index=False)

    step("PREPARE", prepare)
    step("STAGE0", stage0)
    step("STAGE1", stage1)
    step("NORMALIZE", normalize)
    step("MAP", mapping)
    chosen = root / ("mapped_results.csv" if mode == "STANDARDIZED" else "final_claims.csv")
    rows, collisions = publication_rows(chosen, work, mode)
    result = {"workId": work, "rows": rows, "collisionCount": collisions, "claimCount": len(rows),
              "executionHash": fingerprint, **budget.usage}
    atomic_json(root / "result.json", result)
    atomic_json(root / "progress.json", {"phase": "VALIDATE"})
    return result


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--config", required=True)
    parser.add_argument("--directory", required=True)
    parser.add_argument("--work-id", required=True)
    parser.add_argument("--mode", choices=["PR_COMPAT", "STANDARDIZED"], default="PR_COMPAT")
    parser.add_argument("--max-calls", type=int, default=2000)
    args = parser.parse_args()
    try:
        execute(args.config, args.directory, args.work_id, args.mode, args.max_calls)
    except Exception as error:
        atomic_json(Path(args.directory) / "error.json", {
            "errorType": type(error).__name__, "message": str(error)[:500],
        })
        raise


if __name__ == "__main__":
    main()
