#!/usr/bin/env python3
"""Validate consistency between .env.example, runtime config references, and local .env."""
from __future__ import annotations

import argparse
import os
import re
import sys
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

PLACEHOLDER_SOURCES = (
    ROOT / "backend/src/main/resources/application.yml",
    ROOT / "backend/src/main/java/com/paperflow/main/SettingsConfiguration.java",
    ROOT / "backend/src/main/java/com/paperflow/main/VectorConfiguration.java",
    ROOT / "compose.yaml",
)
VITE_CONFIG = ROOT / "frontend/vite.config.ts"
CAUSAL_ENGINE_APP = ROOT / "causal-engine/app.py"

# Container-internal or compose-remapped vars inside causal-engine/app.py
INTERNAL_ENGINE_VARS = {
    "CAUSAL_ENGINE_WORK_DIR",
    "CAUSAL_ENGINE_CONFIG",
    "CAUSAL_PROFILE_VERSION",
    "CAUSAL_MAX_CALLS",
}

CATALOG = ROOT / "backend/src/main/resources/configuration-catalog.txt"
CATALOG_ROWS = [
    line.split("|") for line in CATALOG.read_text(encoding="utf-8").splitlines()
    if line and not line.startswith("#")
]
UI_MANAGED_VARS = {row[0] for row in CATALOG_ROWS if len(row) == 6 and row[3] == "服务"}

CHOICES = {
    "CAUSAL_ENGINE_WORKER_MODE": ("pool", "subprocess"),
    "PAPERFLOW_CAUSAL_SSE_ENABLED": ("true", "false"),
    "PAPERFLOW_VECTOR_MILVUS_TRANSPORT": ("rest", "grpc"),
    "PAPERFLOW_VECTOR_EMBEDDING_ENCODING": ("float", "base64"),
}
INTEGER_RANGES = {
    "PAPERFLOW_VECTOR_SYNC_BATCH_SIZE": (1, 1000),
    "PAPERFLOW_VECTOR_BUFFER_BYTES": (1048576, 268435456),
    "PAPERFLOW_CAUSAL_REFRESH_IDLE_MS": (1, 60000),
    "PAPERFLOW_CAUSAL_REFRESH_MAX_WAIT_MS": (1, 60000),
}

LEGACY_COMPAT_VARS = {"PAPERFLOW_LEGACY_STORAGE", "DATA_ROOT"}
PLACEHOLDER_PATTERNS = ("/path/to/", "change-me-")

ACTIVE_LINE_RE = re.compile(r"^([A-Z][A-Z0-9_]*)=(.*)$")
COMMENTED_LINE_RE = re.compile(r"^#\s*([A-Z][A-Z0-9_]*)=(.*)$")
SPRING_VAR_RE = re.compile(r"\$\{([A-Z][A-Z0-9_]+)")
VITE_ENV_RE = re.compile(r"\benv\.([A-Z][A-Z0-9_]+)\b")
PY_ENV_RE = re.compile(r'os\.environ(?:\.get\(\s*|\[\s*)"([A-Z][A-Z0-9_]+)"')


def parse_env_file(path: Path) -> tuple[dict[str, str], set[str], list[str]]:
    """Return (active_kv, all_documented_keys, duplicate_keys)."""
    active: dict[str, str] = {}
    documented: set[str] = set()
    duplicates: list[str] = []
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line:
            continue
        match = ACTIVE_LINE_RE.match(line)
        if match:
            key, value = match.group(1), match.group(2).strip()
            if key in documented:
                duplicates.append(key)
            active[key] = value
            documented.add(key)
            continue
        match = COMMENTED_LINE_RE.match(line)
        if match:
            key = match.group(1)
            if key in documented:
                duplicates.append(key)
            documented.add(key)
    return active, documented, duplicates


def collect_code_env_vars() -> set[str]:
    found: set[str] = set()
    for path in PLACEHOLDER_SOURCES:
        found.update(SPRING_VAR_RE.findall(path.read_text(encoding="utf-8")))
    found.update(VITE_ENV_RE.findall(VITE_CONFIG.read_text(encoding="utf-8")))
    py_vars = set(PY_ENV_RE.findall(CAUSAL_ENGINE_APP.read_text(encoding="utf-8")))
    found.update(py_vars - INTERNAL_ENGINE_VARS)
    return found


def check_reference(markdown: str, documented: set[str]) -> list[str]:
    # Only the first column identifies an entry. Other cells may cross-reference it.
    rows = Counter(re.findall(r"^\|\s*`([A-Z][A-Z0-9_]*)`\s*\|", markdown, re.MULTILINE))
    errors = []
    for key in sorted(documented - rows.keys()):
        errors.append(f"configuration-reference.md is missing {key}")
    for key in sorted(rows.keys() - documented):
        errors.append(f"configuration-reference.md lists unknown key {key}")
    for key, count in rows.items():
        if count > 1:
            errors.append(f"configuration-reference.md repeats {key}")
    return errors


def check_repo(example_path: Path) -> tuple[list[str], dict[str, str], set[str]]:
    errors: list[str] = []
    if not example_path.is_file():
        return [f"Missing template file: {example_path}"], {}, set()

    required_active, documented, duplicates = parse_env_file(example_path)
    if duplicates:
        errors.append(f".env.example contains duplicate keys: {', '.join(sorted(set(duplicates)))}")

    if any(len(row) != 6 for row in CATALOG_ROWS) or Counter(row[0] for row in CATALOG_ROWS) != Counter(documented):
        errors.append("configuration-catalog.txt must contain one six-column entry for every .env.example key")

    code_vars = collect_code_env_vars()
    undocumented = sorted(code_vars - documented)
    if undocumented:
        errors.append(
            ".env.example is missing env vars referenced in code/config: " + ", ".join(undocumented)
        )
    orphaned = sorted(documented - code_vars)
    if orphaned:
        errors.append(
            ".env.example declares unused env vars not referenced in code/config: " + ", ".join(orphaned)
        )
    return errors, required_active, documented


def check_local_env(
    env_path: Path,
    required_keys: set[str],
    documented_keys: set[str],
    check_paths: bool,
) -> tuple[list[str], list[str]]:
    errors: list[str] = []
    warnings: list[str] = []
    active, _, duplicates = parse_env_file(env_path)
    if duplicates:
        errors.append(f"{env_path.name} contains duplicate keys: {', '.join(sorted(set(duplicates)))}")

    unknown = sorted(set(active) - documented_keys)
    if unknown:
        errors.append(f"{env_path.name} contains unknown keys (check spelling): {', '.join(unknown)}")

    for key, choices in CHOICES.items():
        if key in active and active[key] not in choices:
            errors.append(f"{env_path.name} requires {key} to be one of {', '.join(choices)}")
    for key, (minimum, maximum) in INTEGER_RANGES.items():
        if key in active and (not active[key].isdecimal() or not minimum <= int(active[key]) <= maximum):
            errors.append(f"{env_path.name} requires {key} in the range {minimum}–{maximum}")

    engine_timeout = active.get("CAUSAL_ENGINE_TASK_TIMEOUT_SECONDS", "3600")
    if not engine_timeout.isdecimal() or int(engine_timeout) < 1:
        errors.append(f"{env_path.name} requires a positive CAUSAL_ENGINE_TASK_TIMEOUT_SECONDS")

    idle = active.get("PAPERFLOW_CAUSAL_REFRESH_IDLE_MS", "10000")
    max_wait = active.get("PAPERFLOW_CAUSAL_REFRESH_MAX_WAIT_MS", "60000")
    if idle.isdecimal() and max_wait.isdecimal() and int(idle) > int(max_wait):
        errors.append(f"{env_path.name} requires the causal refresh idle time to be at most the maximum wait")

    has_jdbc_url = bool(active.get("PAPERFLOW_JDBC_URL"))
    db_parts = {"PAPERFLOW_DB_HOST", "PAPERFLOW_DB_PORT", "PAPERFLOW_DB_NAME", "PAPERFLOW_DB_SCHEMA"}
    for key in sorted(required_keys):
        if has_jdbc_url and key in db_parts:
            continue
        value = active.get(key, "")
        if not value:
            errors.append(f"{env_path.name} is missing required value for {key}")
        elif any(pattern in value for pattern in PLACEHOLDER_PATTERNS):
            errors.append(f"{env_path.name} still has placeholder value for {key}: {value}")

    for key in sorted(LEGACY_COMPAT_VARS & set(active)):
        if active[key]:
            warnings.append(
                f"{env_path.name} sets legacy variable {key}; consolidate into PAPERFLOW_STORAGE and remove {key}."
            )

    ui_overridden = sorted(k for k in UI_MANAGED_VARS if active.get(k))
    if ui_overridden:
        warnings.append(
            f"{env_path.name} sets UI-managed keys ({', '.join(ui_overridden)}); "
            "once saved in 「系统管理 → 服务配置」, database settings override .env."
        )

    if active.get("PAPERFLOW_ADMIN_PASSWORD"):
        warnings.append(
            f"{env_path.name} still contains plaintext PAPERFLOW_ADMIN_PASSWORD; "
            "comment out or remove it once the initial admin account exists."
        )

    if check_paths and active.get("PAPERFLOW_STORAGE"):
        storage = Path(active["PAPERFLOW_STORAGE"])
        if not storage.is_dir():
            errors.append(f"PAPERFLOW_STORAGE directory does not exist: {storage}")
        elif not os.access(storage, os.R_OK | os.W_OK):
            errors.append(f"PAPERFLOW_STORAGE is not readable/writable: {storage}")

    return errors, warnings


def main() -> int:
    parser = argparse.ArgumentParser(description="Check Paperflow .env.example and .env drift.")
    parser.add_argument("--repo-only", action="store_true",
                        help="Check code, template and configuration reference without reading .env.")
    parser.add_argument("--env", type=Path, default=ROOT / ".env", help="Path to local .env file.")
    parser.add_argument("--check-paths", action="store_true", help="Also verify PAPERFLOW_STORAGE exists and is writable.")
    args = parser.parse_args()

    example_path = ROOT / ".env.example"
    errors, required_active, documented = check_repo(example_path)
    warnings: list[str] = []

    if args.repo_only:
        reference = ROOT / "docs/configuration-reference.md"
        if reference.is_file():
            errors.extend(check_reference(reference.read_text(encoding="utf-8"), documented))
        else:
            errors.append(f"Missing configuration reference: {reference}")
    elif args.env.is_file():
        env_errors, env_warnings = check_local_env(
            args.env, set(required_active), documented, args.check_paths
        )
        errors.extend(env_errors)
        warnings.extend(env_warnings)
    else:
        warnings.append(f"Local env file not found ({args.env}); ran template checks only.")

    for warning in warnings:
        print(f"[WARN] {warning}")
    for error in errors:
        print(f"[ERROR] {error}", file=sys.stderr)

    if errors:
        return 1

    print(
        f"[OK] Env config check passed "
        f"({len(documented)} documented vars, {len(required_active)} tier-1 required)."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
