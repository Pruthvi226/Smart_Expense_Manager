"""Loopback benchmark of real Uvicorn processes. No external target, JWT or live data."""
import argparse
import asyncio
import importlib.metadata
import json
import math
import os
import platform
import secrets
import socket
import sqlite3
import subprocess
import sys
import tempfile
import time
import uuid
from datetime import datetime, timezone
from decimal import Decimal
from pathlib import Path

import httpx
import psutil

ROOT = Path(__file__).resolve().parents[1]
DAILY = {f"2026-11-{d:02}": "12.34" for d in range(1, 31)}
SNAPSHOT = dict(startDate="2026-11-01", endDate="2026-11-30", months=1, daily=DAILY,
                heatmap={k: 1 for k in DAILY}, currentCategories={"Food": "370.20"},
                previousCategories={"Food": "185.10"}, currentYear="370.20", previousYear="185.10")
ROUTES = ("analytics", "event_write", "inbox_read")


def require(ok):
    if not ok:
        raise RuntimeError("Response validation failed")


def summary(samples):
    times = sorted(t for t, ok in samples if ok)
    result = {"attempts": len(samples), "errors": len(samples)-len(times)}
    for p in (50, 95, 99):
        result[f"p{p}_ms"] = round(times[math.ceil(p*len(times)/100)-1], 3) if times else None
    return result


class Server:
    def __init__(self, module, env):
        self.module, self.env = module, env
        self.proc = None

    async def start(self):
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
            self.base = f"http://127.0.0.1:{port}"
            cmd = [sys.executable, "-m", "uvicorn", self.module, "--fd", str(sock.fileno()),
                   "--limit-concurrency", "32", "--no-access-log", "--log-level", "error"]
            if self.module.endswith("factory"):
                cmd.append("--factory")
            self.proc = subprocess.Popen(cmd, env=self.env, cwd=ROOT/"microservices", pass_fds=[sock.fileno()])
        self.monitor = psutil.Process(self.proc.pid)
        async with httpx.AsyncClient(trust_env=False, timeout=1) as client:
            for _ in range(150):
                if self.proc.poll() is not None:
                    raise RuntimeError("Server failed to start")
                try:
                    if (await client.get(self.base + "/health")).status_code == 200:
                        return
                except httpx.RequestError:
                    pass
                await asyncio.sleep(.1)
        raise RuntimeError("Server readiness timed out")

    def stop(self):
        if self.proc and self.proc.poll() is None:
            self.proc.terminate()
            try:
                self.proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                self.proc.kill()
                self.proc.wait()


async def run(seconds, clients, hz, directory):
    token = secrets.token_hex(32)
    db = Path(directory)/"inbox.db"
    env = dict(os.environ, APP_MICROSERVICES_TOKEN=token, NOTIFICATION_DB=str(db))
    analytics = Server("analytics:app", env)
    inbox = Server("notifications:app_factory", env)
    servers = {"analytics": analytics, "notifications": inbox}
    measurements = {r: [] for r in ROUTES}
    expected = [0] * clients
    last = {}
    samples = {name: [] for name in servers}
    try:
        for server in servers.values():
            await server.start()
        async with httpx.AsyncClient(trust_env=False, timeout=6, headers={"Authorization": "Bearer "+token}) as client:
            async def action(index, route):
                uid = index + 1
                if route == "analytics":
                    r = await client.post(analytics.base+"/internal/v1/analytics", json=SNAPSHOT)
                    r.raise_for_status()
                    data = r.json()
                    require(Decimal(data["averageDailySpending"]) == Decimal("12.34")
                            and len(data["movingAverage"]) == 30 and data["categoryGrowth"]["Food"] == 100)
                elif route == "event_write":
                    event = dict(eventId=str(uuid.uuid4()), userId=uid, type="WELCOME", title="Bench", message="Synthetic")
                    r = await client.post(inbox.base+"/internal/v1/events", json=event)
                    r.raise_for_status()
                    require(r.json()["duplicate"] is False)
                    expected[index] += 1
                    last[index] = event
                else:
                    r = await client.get(inbox.base+f"/internal/v1/users/{uid}/notifications")
                    r.raise_for_status()
                    data = r.json()
                    require(data["totalElements"] == expected[index] and len(data["content"]) == min(20, expected[index])
                            and all(n["userId"] == uid for n in data["content"]))

            for i in range(clients):
                for route in ROUTES:
                    await action(i, route)
            for server in servers.values():
                server.monitor.cpu_percent()
            begin = time.monotonic()
            end = begin + seconds
            async def worker(i):
                n = 0
                due = begin
                while due < end:
                    await asyncio.sleep(max(0, due-time.monotonic()))
                    t = time.monotonic()
                    if t >= end:
                        break
                    r = ROUTES[(i+n) % len(ROUTES)]
                    try:
                        await action(i, r)
                        ok = True
                    except Exception:
                        ok = False
                    measurements[r].append(((time.monotonic()-t)*1000, ok))
                    n += 1
                    due = t + 1/hz

            async def sample():
                while time.monotonic() < end:
                    await asyncio.sleep(min(1, max(0, end-time.monotonic())))
                    for name, server in servers.items():
                        p = server.monitor
                        samples[name].append((p.memory_info().rss, p.cpu_percent()))

            await asyncio.gather(sample(), *(worker(i) for i in range(clients)))
            elapsed = time.monotonic()-begin
            resources = {name: {"peak_sampled_rss_mib": round(max(x for x,_ in s)/1048576,2),
                                "mean_cpu_pct_of_one_core": round(sum(y for _,y in s)/len(s),2),
                                "samples": len(s)} for name,s in samples.items()}
            inbox.stop()
            restart = time.monotonic()
            await inbox.start()
            recovery = time.monotonic()-restart
            for i, event in last.items():
                replay = await client.post(inbox.base+"/internal/v1/events", json=event)
                require(replay.json()["duplicate"] is True)
                await action(i, "inbox_read")
            with sqlite3.connect(db) as conn:
                require(conn.execute("PRAGMA integrity_check").fetchone()[0] == "ok")
                require(conn.execute("SELECT count(*) FROM notifications").fetchone()[0] == sum(expected))
            overall = summary([pair for samples in measurements.values() for pair in samples])
            return {"scope": "Two standalone internal HTTP services, synthetic data, warmed connections. Excludes gateway, Java, MySQL, TLS and AWS.",
                    "utc": datetime.now(timezone.utc).isoformat(), "python": platform.python_version(),
                    "versions": {n: importlib.metadata.version(n) for n in ("uvicorn","fastapi","httpx","pydantic","psutil")},
                    "seconds": seconds, "clients": clients, "rate_limit_per_client": hz, "elapsed_s":round(elapsed,3),
                    "success_per_s":round((overall["attempts"]-overall["errors"])/elapsed,3), "overall":overall,
                    "routes":{k: summary(v) for k,v in measurements.items()}, "processes":resources,
                    "clean_restart_to_health_ms": round(1000*recovery,2), "replays_suppressed":len(last),
                    "rows_after_restart_including_warmup":sum(expected),"sqlite_integrity":"ok",
                    "passed": overall["errors"]==0 and all(measurements.values())}
    finally:
        for server in servers.values():
            server.stop()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--seconds", type=int, default=60)
    parser.add_argument("--clients", type=int, default=6)
    parser.add_argument("--hz", type=int, default=3)
    parser.add_argument("--output", type=Path, default=ROOT/"target/component-result.json")
    args = parser.parse_args()
    if not (1 <= args.seconds <= 600 and 1 <= args.clients <= 12 and 1 <= args.hz <= 10):
        parser.error("Use 1..600 seconds, 1..12 clients and 1..10 requests/s/client")
    with tempfile.TemporaryDirectory() as directory:
        result = asyncio.run(run(args.seconds, args.clients, args.hz, directory))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2)+"\n")
    print(json.dumps(result, indent=2))
    raise SystemExit(0 if result["passed"] else 1)
