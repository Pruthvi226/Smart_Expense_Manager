# Distributed platform verification

Updated 2026-12-19. Branch: `feature/distributed-platform`, based on `b05308f`.

The cumulative distributed-platform patch is integrated with the latest grounded Copilot upgrade. Five application services share an allowlisted gateway; identity and ledger have separate MySQL stores, and notifications persist a replay-safe SQLite inbox. The original deployment remains available.

## Verification

| Check | Result |
| --- | --- |
| Pinned Python service/gateway tests | 17 passed |
| Frontend unit tests | 8 passed |
| Frontend lint/build | Passed; four existing Fast Refresh export warnings |
| Desktop/mobile Playwright tests | 4 passed |
| Full Maven suite | Running |
| Real MySQL migrations V1–V6 | Pending |
| Distributed Docker images/API tests | Running |
| Synthetic snapshot migration rehearsal | Pending |
| Authenticated workload probe | Pending |
| GitHub Actions | Pending publication |

Local evidence is stored under ignored `target/`: `distributed-python-tests.log`, `distributed-frontend-test.log`, `distributed-browser-tests.log`, `distributed-maven-verification.log`, and `distributed-docker-build.log`. Generated credentials and build outputs are excluded from commits.

## Corrections made during integration

- Updated the MySQL schema gate for all six migrations and the transfer test for locked account reads and permanent replay lookup.
- Added ledger integration tests for service credentials, transaction rollback, atomic response journaling/outbox, and deletion tombstones.
- Explicitly initialize synthetic ledger user defaults and compare replay expiry using the same application clock.
- Return a controlled gateway error for malformed identity deletion responses; test concurrent notification replay, erasure, and late events.
- Use unique disposable Compose projects for CI and migration rehearsal; reject destination financial, credential, outbox, inbox, or tombstone state before migration writes.
- Exercise post-migration authentication, export, ownership, notification read state, and identifier allocation. Migration rehearsal creates synthetic data and removes only resources it created.
- Add a paced, authenticated workload probe with per-route latency/error measurements and synthetic-account cleanup.

## Deployment status

No cloud resources or production cutover are part of this verification. A synthetic migration is not a rehearsal against a real backup. Before production, restore and reconcile an authorized backup on isolated staging, verify restore/rollback, measure a sustained representative workload, configure TLS/backups/monitoring, and agree on a write freeze and cutover window.

Notifications, gateway limits, and outbox workers are configured for single-instance staging. This release does not establish high availability or production capacity. See [the deployment and migration procedure](DISTRIBUTED_PLATFORM.md).
