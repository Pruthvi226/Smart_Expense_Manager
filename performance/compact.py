"""Disposable CI only. Run inside the bundle's network namespace."""
from concurrent.futures import ThreadPoolExecutor
from datetime import date
from http.client import HTTPConnection
from time import perf_counter, sleep
from threading import Barrier
from math import ceil
import secrets
import json

def request(path, token=None, data=None, port=10000, expected=(200, 201)):
    conn = HTTPConnection("127.0.0.1", port, timeout=15)
    headers = {"Content-Type": "application/json", "X-Correlation-ID": "ci-" + secrets.token_hex(8)}
    if token:
        headers["Authorization"] = "Bearer " + token
    if data:
        headers["Idempotency-Key"] = secrets.token_hex(16)
    try:
        conn.request("POST" if data else "GET", path, json.dumps(data) if data else None, headers)
        res = conn.getresponse()
        raw = res.read()
        assert res.status in expected, (path, res.status)
        if path.startswith("/api/") and res.status == 200:
            assert res.getheader("X-Correlation-ID") == headers["X-Correlation-ID"]
        return res.status, raw
    finally:
        conn.close()

assert b"<html" in request("/")[1].lower()
request("/actuator/prometheus", expected=(404,))
request("/actuator", expected=(404,))
users = 12
gate = Barrier(users, timeout=30)
prefix = "/api/v1/"
def register(i):
    return json.loads(request(prefix + "auth/register", data=dict(
        name="Test User", email=f"qa{i}@example.com", password="Aa3!" + secrets.token_hex(16)))[1])["token"]

def session(i):
    token = tokens[i]
    amount = i + 1
    gate.wait()
    latencies = []
    for j in range(6):
        start = perf_counter()
        if j == 1:
            request(prefix + "expenses", token, dict(title="Synthetic", category="Food",
                    amount=amount, expenseDate=str(date.today())))
        else:
            summary = json.loads(request(prefix + "dashboard/summary", token)[1])
            assert summary["totalExpenses"] == (amount if j else 0), (i, j)
        latencies.append((perf_counter() - start) * 1000)
    return latencies

with ThreadPoolExecutor(users) as pool:
    tokens = list(pool.map(register, range(users)))
    start = perf_counter()
    samples = sorted(v for run in pool.map(session, range(users)) for v in run)
    elapsed = perf_counter() - start
print("CHECK proxy", len(samples), "requests", round(len(samples)/elapsed, 2), "req/s",
      "p50/95/99 ms", [round(samples[ceil(p*len(samples))-1], 2) for p in (.5,.95,.99)])
# Cross 100 aggregate calls. Keep the probe under the independent edge limit.
for _ in range(3):
    for token in tokens:
        sleep(.03)
        request(prefix + "dashboard/summary", token)
print("CHECK 120 aggregate calls without cross-account throttle")
for _ in range(100 - 6 - 3):
    sleep(.03)
    request(prefix + "dashboard/summary", tokens[0])
request(prefix + "dashboard/summary", tokens[0], expected=(429,))
other = request(prefix + "dashboard/summary", tokens[1])[1]
assert json.loads(other)["totalExpenses"] == 2
print("CHECK account A throttled at 101, account B still correct")
assert json.loads(request("/actuator/health/readiness")[1])["status"] == "UP"
metrics = request("/actuator/prometheus", port=8080)[1].decode()
print("CHECK counters", [line for line in metrics.splitlines() if line.startswith("sem_expense")])
for metric in ("http_server_requests_seconds_bucket", "hikaricp_connections", "jvm_memory_used_bytes", "sem_expense_commits_total"):
    assert metric in metrics, metric
assert sum(float(line.split()[1]) for line in metrics.splitlines()
           if line.startswith("sem_expense_commits_total")) == users
assert 'category="Food"' not in metrics
print("CHECK private scrape and public denial passed")
