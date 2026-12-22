"""Collect resource, correctness and cleanup evidence on a disposable Compose stack."""
import json
import os
from pathlib import Path
import subprocess
import sys
import time
from concurrent.futures import ThreadPoolExecutor

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "target"
COMPOSE = ["docker", "compose", "-f", "compose.distributed.yml"]
SERVICES = ("identity", "ledger", "identity-db", "ledger-db", "notifications", "analytics", "gateway")


def execute(*args):
    # Capture output so that only numeric measurements reach the public artifact.
    return subprocess.run(args, check=True, capture_output=True, text=True, cwd=ROOT, timeout=25).stdout.strip()


def sql(service, query):
    return execute(*COMPOSE, "exec", "-T", service, "sh", "-c",
                   'MYSQL_PWD="$MYSQL_PASSWORD" mysql -N -B -u"$MYSQL_USER" "$MYSQL_DATABASE" -e "$1"', "_", query)


def to_mib(value):
    amount = value.split("/")[0].strip()
    for suffix, factor in (("GiB",1024),("MiB",1),("KiB",1/1024),("GB",1e9/2**20),
                           ("MB",1e6/2**20),("kB",1e3/2**20),("B",1/2**20)):
        if amount.endswith(suffix):
            return round(float(amount[:-len(suffix)]) * factor, 3)
    raise ValueError("Unknown Docker memory unit")


def resource_sample(containers):
    raw = execute("docker", "stats", "--no-stream", "--format", "{{json .}}", *containers)
    values = {}
    for line in raw.splitlines():
        item = json.loads(line)
        service = containers[item["Name"]]
        values[service] = {"cpu_percent": float(item["CPUPerc"].rstrip("%")), "memory_mib": to_mib(item["MemUsage"])}
    if set(values) != set(SERVICES):
        raise RuntimeError("Incomplete Docker telemetry")
    for service in ("identity-db", "ledger-db"):
        result = sql(service, "SHOW GLOBAL STATUS LIKE 'Threads_connected'; SELECT COUNT(*) FROM microservice_outbox;")
        threads, pending = result.splitlines()
        values[service].update(connections_including_probe=int(threads.split()[-1]), pending_events=int(pending))
    return values


def erased(ids):
    if not ids or not all(type(i) is int and i > 0 for i in ids) or len(set(ids)) != len(ids):
        raise ValueError("Invalid synthetic subject IDs")
    selection = "(" + ",".join(map(str,ids)) + ")"
    for db in ("identity-db", "ledger-db"):
        criteria = [("users", "id"), ("microservice_outbox","user_id")]
        if db == "ledger-db":
            criteria += [("expenses", "user_id"), ("accounts","user_id")]
        for table, col in criteria:
            if int(sql(db, f"SELECT COUNT(*) FROM {table} WHERE {col} IN {selection}")):
                return False
    if int(sql("ledger-db", f"SELECT COUNT(*) FROM distributed_ledger_actors WHERE deleted=TRUE AND user_id IN {selection}")) != len(ids):
        return False
    check = """import sqlite3, os, sys
ids = tuple(map(int, sys.argv[1:]))
marks = ','.join('?' for _ in ids)
with sqlite3.connect('file:' + os.environ['NOTIFICATION_DB'] + '?mode=ro',uri=True) as c:
    for table in ['deleted_users', 'notifications']:
        print(c.execute(f'SELECT count(*) FROM {table} WHERE user_id IN ({marks})',ids).fetchone()[0])
"""
    return execute(*COMPOSE, "exec", "-T", "notifications", "python", "-c", check, *map(str,ids)).split() == [str(len(ids)), "0"]


def main():
    if not os.environ.get("COMPOSE_PROJECT_NAME","").startswith("sem-distributed-ci-"):
        raise SystemExit("Only run on a dedicated sem-distributed-ci-* verification project")
    port = int(os.environ.get("SEM_DISTRIBUTED_PORT", "3200"))
    origin = execute(*COMPOSE, "port", "gateway", "8000")
    if origin != f"127.0.0.1:{port}":
        raise SystemExit("Compose gateway port mismatch")
    OUT.mkdir(exist_ok=True)
    containers = {}
    for service in SERVICES:
        cid = execute(*COMPOSE,"ps","-q",service)
        containers[execute("docker","inspect","--format","{{.Name}}",cid).lstrip("/")] = service
    samples = []
    report = {"commit":os.environ.get("GITHUB_SHA"), "samples":samples, "passed":False}
    path = OUT / "distributed-load-result.json"
    path.unlink(missing_ok=True)
    try:
        with ThreadPoolExecutor(max_workers=1) as pool:
            start = time.monotonic()
            probe = pool.submit(subprocess.run, [sys.executable,"performance/distributed_load.py","--users","5",
                "--seconds","120","--base-url","http://"+origin], cwd=ROOT, timeout=420)
            while not probe.done():
                values = resource_sample(containers)
                samples.append({"seconds":round(time.monotonic()-start,2), "services":values})
                if not probe.done():
                    time.sleep(4)
            status = probe.result().returncode
        data = json.loads(path.read_text())
        if status or not data["passed"] or len(data["synthetic_subject_ids"]) != 5:
            raise RuntimeError("Workload validation failed")
        if len(samples)<2:
            raise RuntimeError("Insufficient resource observations")
        if min(x["successful"] for x in data["routes"].values()) < 100:
            raise RuntimeError("Insufficient route coverage (need 100 successes per route)")
        report["sampled_peaks"] = {s:{key:max(row["services"][s][key] for row in samples)
                                    for key in samples[0]["services"][s]} for s in SERVICES}
        started = time.monotonic()
        while not erased(data["synthetic_subject_ids"]):
            if time.monotonic()-started>120:
                raise RuntimeError("Erasure/outbox timeout")
            time.sleep(2)
        report["erasure_verified"] = True
        report["post_probe_cleanup_wait_s"] = round(time.monotonic()-started,3)
        report["passed"] = True
        print("Verified all five synthetic subjects, both outboxes, ledger records and notification erasure.")
        print(json.dumps(report["sampled_peaks"],indent=2))
    finally:
        (OUT/"distributed-resources.json").write_text(json.dumps(report,indent=2)+"\n")


if __name__ == "__main__":
    main()
