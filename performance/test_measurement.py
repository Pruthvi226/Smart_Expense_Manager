"""Offline checks for the measurement harness. No Docker or remote system required."""
from decimal import Decimal
import json
import unittest
from unittest.mock import patch

import distributed_load as load
import verify_stack as stack


class MeasurementTests(unittest.TestCase):
    def test_nearest_rank_and_failure_accounting(self):
        result = load.summarize(list(range(100, 0, -1)), 3)
        self.assertEqual(result, {"requests": 103, "errors": 3, "successful": 100,
                                  "latency_ms": {"p50": 50, "p95": 95, "p99": 99}})

    def test_empty_sample_is_not_zero_latency(self):
        self.assertIsNone(load.summarize([], 1)["latency_ms"]["p95"])

    def test_cross_user_and_malformed_results_rejected_on_every_route(self):
        user = dict(amount=Decimal("12.34"), expense_id=9, account_name="A")
        results = [{"content": [{"id": 9, "amount": 12.34}]}, {"totalExpenses": "12.34"},
                   {"highestSpendingDay": {"amount": "12.34"}}, [{"name": "A"}]]
        for route, result in zip(load.ROUTES, results, strict=True):
            load.validate(route, result, user)
            for wrong in [None, {}, []]:
                with self.assertRaises(load.ProbeError):
                    load.validate(route, wrong, user)
            with self.assertRaises(load.ProbeError):
                load.validate(route, result, dict(user, amount=Decimal(13), account_name="B"))

    def test_memory_normalization(self):
        self.assertEqual(stack.to_mib("1.5GiB / 2GiB"), 1536)
        self.assertEqual(stack.to_mib("512KiB"), 0.5)
        with self.assertRaises(ValueError):
            stack.to_mib("--")

    def test_telemetry_requires_every_service(self):
        with patch.object(stack, "execute", return_value=""):
            with self.assertRaises(RuntimeError):
                stack.resource_sample({})

    def test_resource_sampling(self):
        names = {"test-"+name: name for name in stack.SERVICES}
        rows = [json.dumps(dict(Name=n, CPUPerc="13.5%", MemUsage="65MiB / 768MiB")) for n in names]
        with patch.object(stack, "execute", return_value="\n".join(rows)), \
                patch.object(stack, "sql", return_value="Threads_connected\t4\n2"):
            result = stack.resource_sample(names)
        self.assertEqual(result["ledger-db"], dict(cpu_percent=13.5, memory_mib=65,
                                                   connections_including_probe=4, pending_events=2))

    def test_unsafe_or_duplicate_subjects_never_reach_database(self):
        with patch.object(stack, "sql") as query:
            for subjects in [[], [True], [0], [1, 1], ["1"]]:
                with self.assertRaises(ValueError):
                    stack.erased(subjects)
            query.assert_not_called()

    def test_cleanup_checks_pending_events_and_retained_notifications(self):
        def counts(db, sql):
            return "2" if "distributed_ledger_actors" in sql else "0"
        with patch.object(stack, "sql", side_effect=counts), patch.object(stack, "execute") as inbox:
            inbox.return_value = "2\n1"
            self.assertFalse(stack.erased([1, 2]))
            inbox.return_value = "2\n0"
            self.assertTrue(stack.erased([1, 2]))
        with patch.object(stack, "sql", side_effect=["0", "1"]):
            self.assertFalse(stack.erased([1, 2]))

    def test_no_implicit_target(self):
        with patch.dict(stack.os.environ, {}, clear=True), patch.object(stack, "execute") as command:
            with self.assertRaises(SystemExit):
                stack.main()
            command.assert_not_called()


if __name__ == "__main__":
    unittest.main()
