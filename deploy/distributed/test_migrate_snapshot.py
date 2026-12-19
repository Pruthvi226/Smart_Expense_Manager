"""Regression checks for migration refusal when destination history remains."""
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest

from migrate_snapshot import check_empty_databases, NOTIFICATION_INSPECT


class MigrationPreflightTest(unittest.TestCase):
    def test_empty_databases_are_accepted(self):
        check_empty_databases(lambda service, query: b"0\n")

    def test_existing_data_and_deletion_history_are_rejected(self):
        for table in ("users", "expenses", "refresh_tokens", "microservice_outbox", "distributed_ledger_actors"):
            with self.subTest(table=table):
                def count(service, query):
                    return b"1\n" if service == "ledger-db" and query.endswith(" "+table) else b"0\n"
                with self.assertRaisesRegex(RuntimeError, table):
                    check_empty_databases(count)

    def test_notification_inspection_detects_tombstones_without_creating_a_database(self):
        temporary_root = Path(__file__).resolve().parents[2]/"target"
        temporary_root.mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(dir=temporary_root) as directory:
            path = Path(directory)/"notifications.sqlite3"
            environment = dict(os.environ, NOTIFICATION_DB=str(path))
            def inspect():
                result = subprocess.run([sys.executable, "-c", NOTIFICATION_INSPECT], env=environment,
                                        check=True, capture_output=True, text=True)
                return json.loads(result.stdout)
            self.assertEqual(inspect(), {"notifications": 0, "processed_events": 0, "deleted_users": 0})
            self.assertFalse(path.exists())
            with sqlite3.connect(path) as connection:
                connection.execute("CREATE TABLE deleted_users(user_id INTEGER PRIMARY KEY)")
                connection.execute("INSERT INTO deleted_users VALUES(42)")
            connection.close()
            self.assertEqual(inspect()["deleted_users"], 1)


if __name__ == "__main__":
    unittest.main()
