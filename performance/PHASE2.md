# Smart Expense Manager · Phase 2 mixed baseline

[GitHub Actions run](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51812256974) · [Machine readable results](phase2-results.json) · [Driver](mixed.py) · [Workflow](../.github/workflows/phase2.yml)

Application commit `f9efe1674023c5789da48e44b2c96b2967ebcdf5`. Benchmark commit `d0aba2e8819298d6fcbbb232a35d3cac35b2a427`. One disposable GitHub hosted runner. No deployment or live requests.

## Measurement

* 90000 business requests in 900.0076 seconds, including final drain. 0 of 90000 scheduled requests missed. 99.999 requests/s and 99.999 validated responses/s.
* 67500 reads and 22500 writes. Error rate 0%. HTTP 429 count 0. Failure breakdown by status or exception `{}`.
* Successful P50 / P95 / P99 latency was 2.94 / 11.083 / 17.644 ms. Including failures it was 2.94 / 11.083 / 17.644 ms.
* 100 of 100 scheduled session refreshes succeeded. Those calls are reported separately from business operations. Warmup succeeded on 12000 of 12000 requests in 120.004 s.
* MySQL reconciliation expected 111700 expenses, found 111700. Missing 0, unexpected 0, differing 0. Compared ID, account owner, title, amount, category, date and version with independent state maintained by each client. This does not validate every derived aggregate or event.

| Operation or minute | Sent | Passed checks | Errors | P50 ms | P95 ms | P99 ms |
|---|---:|---:|---:|---:|---:|---:|
| page | 22500 | 22500 | 0 | 2.517 | 4.175 | 8.457 |
| detail | 18000 | 18000 | 0 | 1.533 | 2.821 | 6.124 |
| dashboard | 13500 | 13500 | 0 | 8.212 | 12.838 | 19.788 |
| analytics | 9000 | 9000 | 0 | 7.409 | 11.621 | 17.096 |
| create | 13500 | 13500 | 0 | 7.884 | 13.87 | 25.85 |
| update | 7200 | 7200 | 0 | 7.931 | 14.58 | 26.596 |
| delete | 1800 | 1800 | 0 | 5.359 | 9.482 | 18.106 |
| income | 2700 | 2700 | 0 | 1.974 | 3.316 | 6.404 |
| budget | 1800 | 1800 | 0 | 2.477 | 3.949 | 7.27 |
| refresh | 100 | 100 | 0 | 3.437 | 5.224 | 5.945 |

## Environment

* AMD EPYC 9V45 96-Core Processor, 4 available logical CPUs, 15983 MiB RAM, Linux hosted image 20261214.36.1, UTC 2026-12-25.
* Java 21 (Temurin), 900 MiB maximum heap, benchmark Spring profile, HikariCP maximum 20 connections, 3 second connection timeout. MySQL 8.0.46 and Redis 7.4.12 in disposable containers. Mail and Kafka disabled. API, databases and Python client shared the runner.
* Sampled every 10 seconds. Host CPU is a percentage of total capacity. Process CPU uses 100% per logical CPU. Java RSS includes native memory. Sampled peaks can miss short spikes.

| Metric | Mean | Minimum | Maximum |
|---|---:|---:|---:|
| host_cpu_pct | 15.11 | 12.9 | 29.4 |
| java_cpu_pct_one_core | 25.77 | 19.4 | 84.8 |
| java_rss_mib | 575.74 | 571.38 | 581.54 |
| host_available_mib | 13891.11 | 13570.86 | 13967.49 |

## Reproduction and interpretation

Use Re-run jobs on the linked workflow run to reproduce the same commit on fresh infrastructure. The workflow only triggers on its dedicated branch when the driver or workflow changes. The raw request CSV and JSON are attached to the run for 14 days. Hosted hardware, dependency versions, calendar dates and timing can vary.

1. Register 100 synthetic accounts through the API. Insert 1,000 expenses per user, one salary and one budget per user. Smoke test all routes, including create, update and delete. Start with 100,000 expenses.
2. Warm up reads for 120 seconds. Use 100 clients with distinct loopback addresses, the same signed sessions and a deterministic shuffled mix per 100 slots. Each client schedules one operation per second with jitter and skips overdue slots. The normal limiter remains active. Refresh sessions at staggered times using the API. No automatic retries.
3. Measure 900 seconds of mixed API traffic. Group requests by start time. Time through response body receipt, excluding validation on success. Percentiles are nearest rank. Check HTTP responses and selected fields, then reconcile committed expenses in MySQL.
4. Inspect all minutes below. This is a paced workload with at most one outstanding operation per client, without external TLS or reverse proxy costs. It cannot establish maximum throughput, real user latency or the capacity of an AWS instance. The prior 10.982 second read-only burst is a different workload and cannot be used as a before/after comparison.

## Minute breakdown

The slowest minute by P95 and P99 was minute 1 (13.294 and 24.369 ms). Updates had the highest endpoint P95 at 14.580 ms. No profiling was performed during this baseline. The offered rate was deliberately limited to 100 business requests per second. No slots were missed.

| Operation or minute | Sent | Passed checks | Errors | P50 ms | P95 ms | P99 ms |
|---|---:|---:|---:|---:|---:|---:|
| min1 | 6000 | 6000 | 0 | 3.312 | 13.294 | 24.369 |
| min2 | 6000 | 6000 | 0 | 2.535 | 10.118 | 14.841 |
| min3 | 6000 | 6000 | 0 | 2.765 | 10.355 | 14.904 |
| min4 | 6000 | 6000 | 0 | 2.666 | 10.311 | 18.174 |
| min5 | 6000 | 6000 | 0 | 3.025 | 11.442 | 20.656 |
| min6 | 6000 | 6000 | 0 | 2.979 | 10.818 | 17.189 |
| min7 | 6000 | 6000 | 0 | 3.038 | 11.128 | 17.143 |
| min8 | 6000 | 6000 | 0 | 2.887 | 10.785 | 15.535 |
| min9 | 6000 | 6000 | 0 | 3.007 | 11.248 | 18.728 |
| min10 | 6000 | 6000 | 0 | 2.918 | 10.849 | 15.393 |
| min11 | 6000 | 6000 | 0 | 2.922 | 10.82 | 15.257 |
| min12 | 6000 | 6000 | 0 | 2.976 | 11.146 | 17.569 |
| min13 | 6000 | 6000 | 0 | 3.343 | 11.991 | 19.267 |
| min14 | 6000 | 6000 | 0 | 2.859 | 10.652 | 14.226 |
| min15 | 6000 | 6000 | 0 | 2.744 | 10.961 | 18.847 |

