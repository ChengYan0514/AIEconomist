from __future__ import annotations

import asyncio
import json
import re

from fastapi import HTTPException
from starlette.concurrency import run_in_threadpool

from .run_state import RunConflict, RunDataNotFound

HEARTBEAT_SECONDS = 10
PROGRESS_SECONDS = 0.25


def parse_cursor(last_id, cursor):
    value = last_id if last_id is not None else cursor
    if value is None:
        return None
    if not re.fullmatch(r"[0-9]{1,18}", value):
        raise HTTPException(status_code=400, detail="Invalid event cursor")
    return int(value)


async def stream(manager, run_id, cursor, pending, finished):
    loop = asyncio.get_running_loop()
    wake = asyncio.Event()

    def notify():
        if not loop.is_closed():
            loop.call_soon_threadsafe(wake.set)

    manager.subscribe(run_id, notify)
    heartbeat = loop.time() + HEARTBEAT_SECONDS
    try:
        while True:
            for item in pending:
                cursor = item["id"]
                data = json.dumps(item["data"], ensure_ascii=False, separators=(",", ":"))
                yield f"id: {cursor}\nevent: {item['event']}\ndata: {data}\n\n"
            if finished:
                return
            if loop.time() >= heartbeat:
                yield ": heartbeat\n\n"
                heartbeat = loop.time() + HEARTBEAT_SECONDS
            try:
                await asyncio.wait_for(wake.wait(), PROGRESS_SECONDS)
            except TimeoutError:
                pass
            wake.clear()
            try:
                pending, finished = await run_in_threadpool(manager.event_replay, run_id, cursor)
            except (RunConflict, RunDataNotFound):
                return  # next connection receives the HTTP replay error
    finally:
        manager.unsubscribe(run_id, notify)
