"""Persistent run snapshots and bounded progress history."""
from __future__ import annotations

import json
from pathlib import Path
from typing import Any

from .run_files import atomic_json


class InvalidRunRequest(ValueError):
    pass


class RunDataNotFound(LookupError):
    pass


class RunConflict(Exception):
    pass


TERMINAL = {"SUCCEEDED": "terminal", "FAILED": "error", "CANCELLED": "cancelled"}
HISTORY_SIZE = 32


def read_json(path: Path) -> dict[str, Any] | None:
    if not path.is_file():
        return None
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None


def snapshot(root: Path, state: dict):
    progress = read_json(root / "progress.json") or {}
    usage = read_json(root / "usage.json") or {"calls": 0, "tokens": 0, "modelVersions": []}
    status = state["status"]
    return {
        "engineRunId": root.name, "status": status,
        "stage": state["stage"] if status == "SUCCEEDED" else progress.get("phase", state["stage"]),
        "usage": usage, "errorCode": state.get("errorCode"), "errorMessage": state.get("errorMessage"),
    }


def append_event(state, snapshot):
    # The journal stores compact status notifications. Result payloads are fetched via GET.
    snapshot = {key: value for key, value in snapshot.items() if key != "result"}
    history = state.setdefault("events", [])
    previous = history[-1] if history else None
    if previous and (previous["event"] in TERMINAL.values() or previous["data"] == snapshot):
        return False
    history.append({"id": previous["id"] + 1 if previous else 1,
                    "event": TERMINAL.get(snapshot["status"], "progress"), "data": snapshot})
    state["events"] = history[-HISTORY_SIZE:]
    return True


def after(history, cursor):
    if cursor is None:
        return history[-1:]
    if cursor < history[0]["id"] - 1 or cursor > history[-1]["id"]:
        raise RunConflict("EVENT_HISTORY_UNAVAILABLE")
    return [item for item in history if item["id"] > cursor]


def save_state(root: Path, state: dict, *, persist=False) -> bool:
    changed = append_event(state, snapshot(root, state))
    if changed or persist:
        atomic_json(root / "state.json", state, durable=True)
    return changed
