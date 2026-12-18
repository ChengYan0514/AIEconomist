"""Run a real PDF through the V1 task, upload, polling and result download endpoints."""
import argparse
import json
from pathlib import Path
import time
from urllib.parse import urljoin, urlsplit
from urllib.request import Request, urlopen
from uuid import uuid4

from .quality_diff import snapshot


def request(base, path, deadline, *, payload=None, headers=None, method="GET"):
    url = urljoin(base.rstrip("/") + "/", path)
    origin = urlsplit(base)
    target = urlsplit(url)
    if (origin.scheme, origin.netloc) != (target.scheme, target.netloc):
        raise ValueError("MinerU returned a different origin")
    remaining = deadline - time.monotonic()
    if remaining <= 0:
        raise TimeoutError("MinerU sample timed out")
    return urlopen(Request(url, data=payload, headers=headers or {}, method=method), timeout=min(10, remaining))


def parse_sample(base, pdf, output, timeout=300, tier=None, check=lambda: None):
    deadline = time.monotonic() + timeout
    content = pdf.read_bytes()
    name = f"{uuid4()}.pdf"
    manifest = {"files": [{"file_name": name, "bytes": len(content)}], "output_formats": ["default"], "ocr_mode": "auto"}
    if tier:
        manifest["tier"] = tier
    with request(base, "v1/tasks", deadline, payload=json.dumps(manifest).encode(),
                 headers={"Content-Type": "application/json"}, method="POST") as response:
        task = json.load(response)
    file = one_file(task, "file_name", name)
    file_id = file["file_id"]
    task_id = task["task_id"]
    uploaded = False
    while True:
        upload = file.get("upload")
        if file["status"] == "waiting-file" and upload and not uploaded:
            with request(base, upload["url"], deadline, payload=content, headers=upload.get("headers"), method="PUT"):
                uploaded = True
        check()
        with request(base, f"v1/tasks/{task_id}", deadline) as response:
            task = json.load(response)
        if task.get("task_id") != task_id:
            raise ValueError("MinerU sample returned a different task ID")
        file = one_file(task, "file_id", file_id)
        if file["status"] == "completed":
            break
        if file["status"] not in {"waiting-file", "pending", "running"}:
            raise ValueError(f"MinerU sample failed: {file['status']}")
        time.sleep(1)
    with request(base, file["result_url"], deadline) as response, output.open("wb") as destination:
        while chunk := response.read1(64 * 1024):
            check()
            if time.monotonic() >= deadline:
                raise TimeoutError("MinerU sample download timed out")
            destination.write(chunk)
    result = snapshot(output)
    if result["missing"] or not result["pages"]:
        raise ValueError(f"MinerU sample produced an incomplete result: {result['missing']}")


def one_file(task, field, expected):
    files = [file for file in task["files"] if file[field] == expected]
    if len(files) != 1:
        raise ValueError("MinerU returned an ambiguous sample receipt")
    return files[0]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("url")
    parser.add_argument("pdf", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--timeout", type=int, default=300)
    parser.add_argument("--tier", choices=["flash", "basic", "standard", "advanced"])
    args = parser.parse_args()
    parse_sample(args.url, args.pdf, args.output, args.timeout, args.tier)


if __name__ == "__main__":
    main()
