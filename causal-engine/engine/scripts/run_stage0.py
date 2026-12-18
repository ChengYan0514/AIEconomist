from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from typing import Any, Dict, List

if __package__:
    from .common import (
        custom_id_parts,
        ensure_dir,
        get_message_content,
        get_openai_client,
        load_config,
        parse_json_content,
        read_text,
        resolve_path,
        write_jsonl,
    )
else:
    from common import (
        custom_id_parts,
        ensure_dir,
        get_message_content,
        get_openai_client,
        load_config,
        parse_json_content,
        read_text,
        resolve_path,
        write_jsonl,
    )


def resolve_input_jsons(config_path: Path, input_json_path: str) -> List[Path]:
    raw = str(input_json_path).strip()
    if not raw:
        raise ValueError("stage0.input_json_path is required.")

    if any(token in raw for token in ["*", "?", "["]):
        base_dir = resolve_path(config_path, str(Path(raw).parent))
        pattern = Path(raw).name
        files = sorted(base_dir.glob(pattern))
    else:
        file_path = resolve_path(config_path, raw)
        files = [file_path] if file_path.exists() else []

    if not files:
        raise FileNotFoundError(f"No Stage 0 input JSON files found for: {raw}")
    return files


def format_block_set(blocks: List[Dict[str, Any]]) -> str:
    return json.dumps(blocks, ensure_ascii=False, indent=2)


def build_requests(config_path: Path, cfg=None) -> tuple[Dict[str, Any], List[Dict[str, Any]], Path]:
    cfg = cfg if cfg is not None else load_config(config_path)
    stg = cfg["stage0"]
    model_type = cfg["pipeline"]["stage0"]["model_type"]
    model_cfg = cfg["models"][model_type]

    output_dir = resolve_path(config_path, stg["output_dir"])
    ensure_dir(output_dir)

    json_files = resolve_input_jsons(config_path, stg["input_json_path"])
    system_prompt = read_text(resolve_path(config_path, stg["system_prompt_file"]))
    with resolve_path(config_path, stg["response_schema_file"]).open("r", encoding="utf-8") as f:
        schema = json.load(f)

    iters = int(stg.get("iterations", 1))
    requests: List[Dict[str, Any]] = []

    for json_path in json_files:
        with json_path.open("r", encoding="utf-8") as f:
            source = json.load(f)
        if not isinstance(source, dict):
            raise ValueError(f"Stage 0 input must be a JSON object: {json_path}")

        paper_title = str(source.get("paper_title", "")).strip()
        block_set = source.get("block_set", [])
        if not isinstance(block_set, list):
            raise ValueError(f"'block_set' must be a list in {json_path}")

        block_set_text = format_block_set(block_set)
        for i in range(1, iters + 1):
            custom_id = f"{json_path.stem}__s0_i{i}"
            user_prompt = (
                stg["user_prompt_template"]
                .replace("{{paper_title}}", paper_title)
                .replace("{{block_set}}", block_set_text)
            )
            body = {
                "model": model_cfg["model"],
                "messages": [
                    {"role": "system", "content": system_prompt},
                    {"role": "user", "content": user_prompt},
                ],
                "temperature": float(stg.get("temperature", 0.0)),
                "max_tokens": int(stg.get("max_tokens", 4096)),
                "response_format": schema,
            }
            requests.append(
                {
                    "custom_id": custom_id,
                    "method": "POST",
                    "url": "/v1/chat/completions",
                    "body": body,
                    "metadata": {
                        "source_json_file": str(json_path),
                        "paper_title": paper_title,
                        "block_count": len(block_set),
                    },
                }
            )
    return cfg, requests, output_dir


def run(
    config_path: str | Path,
    execute: bool = True,
    max_requests: int | None = None,
    client=None,
    cfg=None,
) -> Path:
    """Pipeline entry for Stage 0.

    Returns the generated stage0_outputs.jsonl path.
    """
    config_path = Path(config_path).resolve()

    cfg, requests, output_dir = build_requests(config_path, cfg)

    if max_requests is not None:
        requests = requests[: max(0, max_requests)]

    req_path = output_dir / "stage0_requests.jsonl"
    req_rows = [
        {
            "custom_id": req["custom_id"],
            "method": req["method"],
            "url": req["url"],
            "body": req["body"],
        }
        for req in requests
    ]
    write_jsonl(req_path, req_rows)
    print(f"[STAGE0] Wrote request file: {req_path}")

    if not execute:
        return req_path

    client = client if client is not None else get_openai_client(cfg, "chat")

    raw_rows = []
    norm_rows = []
    from concurrent.futures import ThreadPoolExecutor, as_completed

    def process_request(req, idx):
        custom_id = req["custom_id"]
        meta = req.get("metadata", {})
        try:
            response = client.chat.completions.create(**req["body"])
            content = get_message_content(response)
            payload = parse_json_content(content)
            if not isinstance(payload, list):
                raise ValueError("Stage 0 response must be a JSON array.")
            status, parse_error = "ok", ""
        except Exception as exc:
            content, payload, status, parse_error = "", [], "error", str(exc)[:200]

        parts = custom_id_parts(custom_id)
        relevant_block_ids = [
            row.get("block_id") for row in payload
            if isinstance(row, dict) and row.get("relevant") is True
        ]

        return {
            "raw": {
                "custom_id": custom_id,
                "paper_id": parts["paper_id"],
                "stage0_iteration": parts["stage0_iteration"],
                "status": status,
                "parse_error": parse_error,
                "source_json_file": meta.get("source_json_file", ""),
                "response_content": content,
            },
            "norm": {
                "base_custom_id_stage_0": custom_id,
                "paper_id": parts["paper_id"],
                "stage0_iteration": parts["stage0_iteration"],
                "source_json_file": meta.get("source_json_file", ""),
                "paper_title": meta.get("paper_title", ""),
                "block_count": meta.get("block_count", 0),
                "screening_results": payload,
                "relevant_block_ids": relevant_block_ids,
                "relevant_block_count": len(relevant_block_ids),
            },
        }

    with ThreadPoolExecutor(max_workers=20) as executor:
        futures = [executor.submit(process_request, r, i) for i, r in enumerate(requests)]
        for future in as_completed(futures):
            result = future.result()
            raw_rows.append(result["raw"])
            norm_rows.append(result["norm"])

    raw_path = output_dir / "stage0_raw_responses.jsonl"
    out_path = output_dir / "stage0_outputs.jsonl"
    write_jsonl(raw_path, raw_rows)
    write_jsonl(out_path, norm_rows)
    print(f"[STAGE0] Wrote normalized outputs: {out_path}")
    return out_path


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--config", required=True)
    parser.add_argument("--execute", action="store_true")
    parser.add_argument("--max-requests", type=int)
    args = parser.parse_args()
    try:
        run(args.config, execute=args.execute, max_requests=args.max_requests)
    except Exception as exc:
        print(exc, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
