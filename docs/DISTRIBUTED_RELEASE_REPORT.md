# Smart Expense Manager distributed verification

## Gemini release verification

[Code be64ba9](https://github.com/Pruthvi226/Smart_Expense_Manager/tree/be64ba9c96b23db06e7ae65b91bf2591b8c8fe26) passed both workflows on 22 December 2026. [Gemini setup, privacy and live smoke test](GEMINI_COPILOT.md)

| Check | Passed | Evidence |
|---|---:|---|
| Java including MySQL and 153 new Copilot cases | 198 | [Backend](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51056673851/job/157642175875) |
| Service and gateway contracts | 23 | [Distributed](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51056673826/job/157642175005) |
| Migration preflight | 3 | Same distributed job |
| Workload and telemetry tests | 9 | Same distributed job |
| Frontend unit | 13 | [Frontend](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51056673851/job/157642175930) |
| Browser checks on desktop and mobile | 6 | Same frontend job |
| Total | 252 | Repeated Maven execution counted once |

The new local financial regression suite exercises ten task templates across fifteen calendar months and three boundary tests. The browser scenarios simulate the HTTP responses. Docker verification passes a simulated Gemini interpretation through the authenticated Java ledger for two isolated accounts, checks local fallback without a key, and rehearses migration on synthetic records. The distributed workflow builds the seven-container stack. The separate main-branch image job is excluded on this feature branch.

The latest paced workload completed 600 authenticated reads with zero errors at 4.997 reads per second. The median was 26.721 ms, p95 was 60.551 ms and p99 was 74.161 ms. These are expenses, dashboard, analytics and accounts timings. No live Google model was called. Provider accuracy, cost and latency require a separate evaluation with a configured key. No AWS cutover was performed.

## Earlier baseline

Measured on 22 December 2026. [Source under test](https://github.com/Pruthvi226/Smart_Expense_Manager/tree/63ee2905e37b1dd8838dcdb3ecc590d303fbfaa6) · [Distributed CI](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51048585550) · [Frontend and backend CI](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51048585564) · [Measurement data](distributed-ci-results.json)

## Decision

The distributed branch passed verification on temporary GitHub-hosted runners. It is ready for an isolated staging demonstration. The current AWS deployment was left unchanged. Plan a separate staging target before moving any live financial records.

## Test results

| Suite | Passed | Evidence |
|---|---:|---|
| Java and MySQL | 45 | [Backend tests](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51048585564/job/157614623657) |
| Independent services and gateway | 17 | [63ee290](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51048585550/job/157614623588) |
| Migration preflight | 3 | [63ee290](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51048585550/job/157614623588) |
| Workload and telemetry regression | 9 | [63ee290](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51048585550/job/157614623588) |
| Frontend unit | 11 | [Frontend job](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51048585564/job/157614624170) |
| Playwright browser scenarios | 4 | [Browser job](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51048585564/job/157614624170) |
| Total | 89 | Duplicate Maven runs counted once |

The earlier [4cfffc4 build](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/50451254609) had 77 tests including eight frontend unit tests. Nine measurement tests and three frontend tests were added. The frontend now accepts successful empty 201 responses on financial planning writes while preserving JSON validation. Splitting React providers and budget helpers removed the four Fast Refresh warnings. The new frontend job reports zero lint warnings and zero errors. The separate main-branch Docker image job was skipped as configured. The distributed workflow built and ran the Docker stack directly.

## Authenticated Docker workload

Each run used a fresh seven-container Compose stack. Five synthetic users each created an account and expense. Each warmed up four routes and then issued at most one read per second for 120 seconds, with a fresh connection per request. Each response had to match the user's seeded data. Times include client-side processing and exclude setup, warm-up and cleanup. Percentiles use nearest rank over successful requests.

| Run | Seconds | Successful | Errors | Success/s | p95 ms | p99 ms |
|---|---:|---:|---:|---:|---:|---:|
| [1ce4c89](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51047758781/job/157611795863) | 120.068 | 600 | 0 | 4.997 | 77.745 | 95.502 |
| [63ee290](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51048585550/job/157614623588) | 120.078 | 600 | 0 | 4.997 | 70.589 | 109.733 |

The two runs used the same backend code. The second includes the frontend fixes. These observations are a repeatability check under a fixed, light workload. They do not establish maximum throughput, latency under saturation, public-network performance or availability.

### Latest run by route

| Read | Successful | Errors | p50 ms | p95 ms | p99 ms |
|---|---:|---:|---:|---:|---:|
| Analytics | 150 | 0 | 34.038 | 82.361 | 109.113 |
| Dashboard/summary | 150 | 0 | 34.137 | 68.429 | 105.036 |
| Expenses | 150 | 0 | 33.778 | 79.412 | 115.100 |
| Planning/accounts | 150 | 0 | 34.557 | 70.047 | 112.755 |
| All reads | 600 | 0 | 34.075 | 70.589 | 109.733 |

### Stack memory and recovery checks

| Run | Samples | Mean MiB | Peak MiB | Compose startup | Cleanup check | Migration rehearsal |
|---|---:|---:|---:|---:|---:|---:|
| [1ce4c89](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51047758781/job/157611795863) | 20 | 1554.3 | 1569.5 | 44 s | 0.914 s | 114 s |
| [63ee290](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51048585550/job/157614623588) | 20 | 1556.3 | 1569.2 | 43 s | 0.880 s | 114 s |

Memory is the sum across seven containers at each sample. It excludes the host OS, build tools, reverse proxy and other applications. Startup is the Compose wait step after image build. The cleanup check starts after the probe exits and includes verification queries. It measures the remaining wait, so it cannot establish total deletion latency. Migration time includes temporary stack setup and teardown for synthetic data.

Keep this stack off the shared 2 GB EC2 instance. The sampled footprint leaves little room for the OS and Scientia. Use a separate host and validate memory headroom during simultaneous writes, restarts and backups before committing to an instance size.

### Latest sampled resource peaks

| Container | Memory MiB | CPU | MySQL connections | Pending outbox rows |
|---|---:|---:|---:|---:|
| identity | 351.10 | 94.87% | — | — |
| ledger | 347.20 | 111.32% | — | — |
| identity-db | 383.80 | 5.19% | 4 | 5 |
| ledger-db | 383.90 | 7.42% | 4 | 0 |
| notifications | 44.34 | 27.10% | — | — |
| analytics | 33.69 | 35.41% | — | — |
| gateway | 45.72 | 30.87% | — | — |

The Docker sampler ran alongside the workload. Docker CPU can exceed 100% when multiple cores are active. Each database count includes the sampler connection. A zero pending count can miss events delivered between samples. Peaks can occur at different times. Do not use the sum as a measured host peak. The distributed-verification-results artifact in each linked workflow contains raw samples, workload timings and migration results.

## Financial correctness and failure recovery

The [end-to-end scenarios](https://github.com/Pruthvi226/Smart_Expense_Manager/blob/63ee2905e37b1dd8838dcdb3ecc590d303fbfaa6/microservices/distributed_e2e.py) and [workload verifier](https://github.com/Pruthvi226/Smart_Expense_Manager/blob/63ee2905e37b1dd8838dcdb3ecc590d303fbfaa6/performance/verify_stack.py) passed on disposable infrastructure.

- Two simultaneous 80-unit transfers competed for a 100-unit balance. One succeeded, one was rejected and replay left a single transfer with balances of 20 and 80.
- Concurrent duplicate expense requests returned the same ID. A different payload with the same key was rejected.
- A financial write succeeded during a notification outage. One matching notification was observed after recovery. Another user could not mark the first user's notification as read.
- Token revocation, database cleanup, cleared outbox entries, ledger deletion markers and notification deletion markers were verified for the five workload accounts. A separate deletion during a ledger outage completed after recovery.
- The [synthetic migration](https://github.com/Pruthvi226/Smart_Expense_Manager/blob/63ee2905e37b1dd8838dcdb3ecc590d303fbfaa6/deploy/distributed/migration_rehearsal.py) reconciled financial rows and sums, checked credential separation and reset-token clearing, refused a repeated import and verified login, export, notification state and ID sequencing.

## Local HTTP measurements on 22 December 2026

Six synthetic clients sent requests to two independent Uvicorn processes over loopback for 90.033 seconds. Each client issued at most three requests per second using warmed connections. The observed throughput was 16.705 successful requests per second. The workload included response validation. It excluded the gateway, Java services, MySQL, public network, TLS and AWS. The result measures a paced workload and cannot predict production capacity.

| Operation | Requests | Errors | p50 ms | p95 ms | p99 ms |
|---|---:|---:|---:|---:|---:|
| Analytics | 502 | 0 | 30.460 | 351.989 | 949.195 |
| Notification write | 500 | 0 | 50.595 | 385.586 | 542.398 |
| Inbox read | 502 | 0 | 54.493 | 361.730 | 578.500 |
| Combined | 1,504 | 0 | 48.234 | 378.783 | 636.050 |

Analytics peaked at 40.63 MiB sampled RSS and averaged 11.38% of one CPU core. Notifications peaked at 42.97 MiB and averaged 20.71% of one core. Each process had 88 resource samples. After a clean stop, a new notification process took 4.586 seconds to reach health. All 506 rows including six warm-ups survived, all six replays were suppressed, and SQLite integrity passed. Abrupt host loss remains untested.

[Raw measurement and dependency versions](component-result.json) include the local package versions. The local FastAPI, Pydantic and Uvicorn versions differ from the deployment pins. To repeat with the deployed pins in a separate Python 3.12 environment run the following commands from the repository root.

```bash
python -m pip install -r microservices/requirements.txt psutil==7.2.2
python performance/component_bench.py --seconds 90 --clients 6 --hz 3
```

## Remaining deployment checks

Identity and ledger use separate MySQL stores with a shared Spring Boot codebase. Rate limiting and the SQLite inbox remain single-instance. Confirm host capacity and sustained load, TLS, secret storage, monitoring, backup restore and rollback in a separate environment. Rehearse a protected production-data migration only after approval. See the [deployment and rollback runbook](DISTRIBUTED_PLATFORM.md).
