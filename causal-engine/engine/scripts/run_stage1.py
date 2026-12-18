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
        extract_token_usage,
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
        extract_token_usage,
        get_message_content,
        get_openai_client,
        load_config,
        parse_json_content,
        read_text,
        resolve_path,
        write_jsonl,
    )

#将论文txt变为api请求
def build_requests(config_path: Path, cfg=None) -> tuple[Dict[str, Any], List[Dict[str, Any]], Path]:
    cfg = cfg if cfg is not None else load_config(config_path)
    stg = cfg["stage1"]
    model_type = cfg["pipeline"]["stage1"]["model_type"]
    model_cfg = cfg["models"][model_type]

    input_dir_raw = stg.get("input_dir")
    if not input_dir_raw:
        input_dir_raw = cfg.get("io", {}).get("input_dir")
    if not input_dir_raw:
        raise KeyError("stage1.input_dir is required")

    input_dir = resolve_path(config_path, input_dir_raw)
    output_dir = resolve_path(config_path, stg["output_dir"])
    ensure_dir(output_dir)

    file_glob = stg.get("file_glob", "*.txt")
    if any(token in file_glob for token in ["*", "?", "["]):
        files = sorted(input_dir.glob(file_glob))
    else:
        files = sorted(input_dir.glob(f"{file_glob}"))
    if not files:
        raise FileNotFoundError(f"No input files found in {input_dir} matching {file_glob}")

    system_prompt = read_text(resolve_path(config_path, stg["system_prompt_file"]))
    with resolve_path(config_path, stg["response_schema_file"]).open("r", encoding="utf-8") as f:
        schema = json.load(f)

    iters = int(stg.get("iterations", 1))
    requests: List[Dict[str, Any]] = []
    for file_path in files:
        paper_text = read_text(file_path)
        #清洗输入文本
        paper_text = paper_text.encode("utf-8", "ignore").decode()
        for i in range(1, iters + 1):
            custom_id = f"{file_path.stem}__s1_i{i}"
            user_prompt = stg["user_prompt_template"].replace("<<PAPER_TEXT_EXTRACT>>", paper_text)
            body = {
                "model": model_cfg["model"],
                "messages": [
                    {"role": "system", "content": system_prompt},
                    {"role": "user", "content": user_prompt},
                ],
                "temperature": float(stg.get("temperature", 0.0)),
                "max_tokens": int(stg.get("max_tokens", 4096)),
                "response_format": {"type": "json_object", "schema": schema},
            }
            requests.append(
                {
                    "custom_id": custom_id,
                    "method": "POST",
                    "url": "/v1/chat/completions",
                    "body": body,
                }
            )
    return cfg, requests, output_dir


def run(config_path, execute=True, max_requests=None, client=None, cfg=None):
    config_path = Path(config_path).resolve()

    try:
        cfg, requests, output_dir = build_requests(config_path, cfg)
    except Exception as e:
        raise RuntimeError(f"[STAGE1] Failed to build requests: {e}")

    if max_requests is not None:
        requests = requests[:max_requests]

    req_path = output_dir / "stage1_requests.jsonl"
    write_jsonl(req_path, requests)
    print(f"[STAGE1] Wrote request file: {req_path}")

    if not execute:
        print("[STAGE1] Dry mode complete.")
        return output_dir

    client = client if client is not None else get_openai_client(cfg, "chat")
    from concurrent.futures import ThreadPoolExecutor, as_completed

    def process_request(req):
        cid = req["custom_id"]
        try:
            response = client.chat.completions.create(**req["body"])
            content = get_message_content(response).encode("utf-8", "ignore").decode()
            payload = parse_json_content(content)
            if not isinstance(payload, dict) or not isinstance(payload.get("edges"), list):
                raise ValueError("Stage 1 response must contain an edges array.")
            status, parse_error = "ok", ""
            token_usage = extract_token_usage(response)
        except Exception as exc:
            content, payload, token_usage = "", {}, None
            status, parse_error = "error", str(exc)[:200]

        parts = custom_id_parts(cid)

        result = {
            "raw": {
                "custom_id": cid,
                "paper_id": parts["paper_id"],
                "stage1_iteration": parts["stage1_iteration"],
                "status": status,
                "parse_error": parse_error,
                "response_content": content,
            },
            "norm": {
                "base_custom_id_stage_1": cid,
                "paper_id": parts["paper_id"],
                "stage1_iteration": parts["stage1_iteration"],
                "edges": payload.get("edges", []),
            },
        }

        if token_usage:
            result["raw"]["token_usage"] = token_usage
            print(f"[STAGE1] Token usage: {token_usage['total_tokens']}")

        return result

    raw_rows = []
    norm_rows = []
    total_tokens = 0

    print("[STAGE1] Starting parallel execution with 20 workers...")

    with ThreadPoolExecutor(max_workers=20) as executor:
        futures = [executor.submit(process_request, req) for req in requests]

        for idx, future in enumerate(as_completed(futures), start=1):
            result = future.result()
            raw_rows.append(result["raw"])
            norm_rows.append(result["norm"])

            if "token_usage" in result["raw"]:
                total_tokens += result["raw"]["token_usage"]["total_tokens"]

            print(f"[STAGE1] Completed {idx}/{len(requests)}")

    print(f"[STAGE1] Total token usage: {total_tokens} tokens")

    raw_path = output_dir / "stage1_raw_responses.jsonl"
    out_path = output_dir / "stage1_outputs.jsonl"

    write_jsonl(raw_path, raw_rows)
    write_jsonl(out_path, norm_rows)

    print(f"[STAGE1] Wrote raw responses: {raw_path}")
    print(f"[STAGE1] Wrote normalized outputs: {out_path}")

    return output_dir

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
