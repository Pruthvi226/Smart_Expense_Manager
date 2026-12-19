#!/usr/bin/env python3
"""Small authenticated workload probe for disposable distributed staging.

Creates synthetic users and financial records, samples four read routes at at
most one request per user per second, then deletes every created user. This is
an observation at the requested workload, not a capacity measurement or SLA.
Account deletion revokes access immediately; downstream erasure is asynchronous.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import date, datetime, timezone
from decimal import Decimal
import json
import math
from pathlib import Path
import secrets
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid


ROUTES = (
    "/api/v1/expenses?size=20",
    "/api/v1/dashboard/summary",
    "/api/v1/analytics?months=1",
    "/api/v1/planning/accounts",
)


class ProbeError(Exception):
    pass


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, fp, code, message, headers, new_url):
        return None


def request(base, method, route, body=None, token=None, expected=(200,)):
    headers = {"Accept": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    if body is not None:
        headers["Content-Type"] = "application/json"
    if method in ("POST", "PUT", "PATCH", "DELETE"):
        headers["Idempotency-Key"] = str(uuid.uuid4())
    req = urllib.request.Request(
        base + route, method=method, headers=headers,
        data=json.dumps(body).encode() if body is not None else None,
    )
    try:
        with urllib.request.build_opener(NoRedirect()).open(req, timeout=15) as response:
            status, raw = response.status, response.read()
    except urllib.error.HTTPError as error:
        status, raw = error.code, error.read()
    except (urllib.error.URLError, TimeoutError, OSError) as error:
        # Record the exception type only; never include credentials or payloads.
        raise ProbeError("Transport failure: " + type(error).__name__) from error
    if status not in expected:
        raise ProbeError(f"HTTP {status}; expected {list(expected)}")
    try:
        return json.loads(raw) if raw else None
    except (ValueError, UnicodeError) as error:
        raise ProbeError("Invalid JSON response") from error


def access_token(response):
    if isinstance(response, dict):
        data = response.get("data", response)
        if isinstance(data, dict):
            value = data.get("accessToken") or data.get("token")
            if isinstance(value, str) and value:
                return value
    raise ProbeError("Authentication response lacks an access token")


def validate(route, result, user):
    if route == ROUTES[0]:
        valid = isinstance(result, dict) and any(
            item.get("id") == user["expense_id"] for item in result.get("content", [])
        )
    elif route == ROUTES[1]:
        valid = isinstance(result, dict) and Decimal(str(result.get("totalExpenses"))) == Decimal("12.34")
    elif route == ROUTES[2]:
        point = result.get("highestSpendingDay", {}) if isinstance(result, dict) else {}
        valid = Decimal(str(point.get("amount"))) == Decimal("12.34")
    else:
        valid = isinstance(result, list) and any(item.get("name") == user["account_name"] for item in result)
    if not valid:
        raise ProbeError("Response does not contain the seeded user's financial data")


def percentile(values, fraction):
    ordered = sorted(values)
    return round(ordered[max(0, math.ceil(len(ordered) * fraction) - 1)], 3) if ordered else None


def bounded_integer(minimum, maximum):
    def parse(value):
        try:
            parsed = int(value)
        except ValueError as error:
            raise argparse.ArgumentTypeError("Expected an integer") from error
        if not minimum <= parsed <= maximum:
            raise argparse.ArgumentTypeError(f"Choose a value from {minimum} through {maximum}")
        return parsed
    return parse


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--users", type=bounded_integer(1, 10), default=5, help="Concurrent synthetic users, 1..10 (default: 5)")
    parser.add_argument("--seconds", type=bounded_integer(1, 60), default=20, help="Workload duration, 1..60 seconds (default: 20)")
    parser.add_argument("--base-url", default="http://127.0.0.1:3200", help="Explicit staging origin (default: loopback port 3200)")
    parser.add_argument("--output", type=Path, default=Path("target/distributed-load-result.json"), help="JSON result path")
    args = parser.parse_args()
    origin = urllib.parse.urlsplit(args.base_url)
    if (origin.scheme not in ("http", "https") or not origin.hostname or origin.username or origin.password
            or origin.query or origin.fragment or origin.path not in ("", "/")):
        parser.error("--base-url must be an HTTP(S) origin without credentials, query, or path")
    base = args.base_url.rstrip("/")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    run_id = uuid.uuid4().hex
    users, errors, cleanup_errors = [], [], []
    metrics = {route: {"latency_ms": [], "errors": 0} for route in ROUTES}
    lock, stop = threading.Lock(), threading.Event()
    elapsed = 0.0

    def worker(user, start):
        next_request, end, iteration = start, start + args.seconds, user["index"]
        while not stop.is_set():
            if stop.wait(max(0, next_request - time.monotonic())) or time.monotonic() >= end:
                return
            route = ROUTES[iteration % len(ROUTES)]
            began, failure = time.monotonic(), None
            try:
                validate(route, request(base, "GET", route, token=user["token"]), user)
            except Exception as error:
                failure = str(error) if isinstance(error, ProbeError) else type(error).__name__
            duration = (time.monotonic() - began) * 1000
            with lock:
                metrics[route]["latency_ms"].append(duration)
                if failure:
                    metrics[route]["errors"] += 1
                    errors.append({"stage": "workload", "user": user["index"], "route": route, "error": failure})
            # Never catch up with a burst after a slow response.
            next_request = max(began + 1.0, time.monotonic())
            iteration += 1

    try:
        request(base, "GET", "/actuator/health/readiness")
        for index in range(args.users):
            user = {"index": index, "email": f"load-{run_id}-{index}@example.com",
                    "password": "Probe!Aa9" + secrets.token_hex(16), "token": None,
                    "account_name": f"Probe {run_id[:12]} {index}"}
            # Keep recovery details before registration in case a response is lost.
            users.append(user)
            result = request(base, "POST", "/api/v1/auth/register", {
                "name": f"Synthetic probe {index}", "email": user["email"], "password": user["password"],
            }, expected=(200, 201))
            user["token"] = access_token(result)
            request(base, "POST", "/api/v1/planning/accounts", {
                "name": user["account_name"], "type": "BANK", "openingBalance": 100, "institution": "Synthetic probe",
            }, token=user["token"], expected=(201,))
            expense = request(base, "POST", "/api/v1/expenses", {
                "title": f"Probe {run_id[:12]} {index}", "amount": "12.34", "category": "Transport",
                "expenseDate": date.today().isoformat(), "description": "Disposable workload probe",
            }, token=user["token"], expected=(200, 201))
            user["expense_id"] = expense["id"]
        start = time.monotonic()
        try:
            with ThreadPoolExecutor(max_workers=args.users) as pool:
                futures = [pool.submit(worker, user, start) for user in users]
                try:
                    for future in futures:
                        future.result()
                finally:
                    stop.set()
        finally:
            elapsed = time.monotonic() - start
    except KeyboardInterrupt:
        stop.set()
        errors.append({"stage": "probe", "error": "Interrupted"})
    except Exception as error:
        errors.append({"stage": "setup", "error": str(error) if isinstance(error, ProbeError) else type(error).__name__})
    finally:
        for user in users:
            try:
                if not user["token"]:
                    user["token"] = access_token(request(base, "POST", "/api/v1/auth/login", {
                        "email": user["email"], "password": user["password"],
                    }))
                request(base, "DELETE", "/api/v1/users/account", {"password": user["password"]}, token=user["token"])
                request(base, "GET", "/api/v1/users/profile", token=user["token"], expected=(401,))
            except Exception as error:
                cleanup_errors.append({"user": user["index"], "error": str(error) if isinstance(error, ProbeError) else type(error).__name__})

    routes = {}
    for route, samples in metrics.items():
        values = samples["latency_ms"]
        routes[route] = {"requests": len(values), "errors": samples["errors"],
                         "latency_ms": {"p50": percentile(values, 0.50), "p95": percentile(values, 0.95)}}
    count = sum(route["requests"] for route in routes.values())
    result = {
        "timestamp_utc": datetime.now(timezone.utc).isoformat(), "run_id": run_id, "base_url": base,
        "users": args.users, "requested_seconds": args.seconds, "elapsed_workload_seconds": round(elapsed, 3),
        "pace_requests_per_user_second": 1, "requests": count,
        "throughput_requests_per_second": round(count / elapsed, 3) if elapsed else 0,
        "routes": routes, "errors": errors, "cleanup_errors": cleanup_errors,
        "cleanup": {"users_attempted": len(users), "access_revoked": len(users) - len(cleanup_errors),
                    "downstream_erasure": "Asynchronous; verify outbox completion separately"},
        "passed": not errors and not cleanup_errors,
        "scope": "Observed small authenticated read workload; no capacity or SLA claim",
    }
    encoded = json.dumps(result, indent=2, sort_keys=True)
    args.output.write_text(encoded + "\n", encoding="utf-8")
    print(encoded)
    return 0 if result["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
