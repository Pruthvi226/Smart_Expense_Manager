# Phase 3 · Isolated stress results

[Actions run](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51815016499) · [Measurements and profiles](phase3-results.json) · [Driver](stress.py) · [Workflow](../.github/workflows/phase3.yml)

Application f9efe1674023c5789da48e44b2c96b2967ebcdf5 was unchanged. The load test commit is bf3749e3e4cf505f1b4db6fcfc878544331c117f. Re-run the linked workflow on GitHub to repeat all three levels. No public HTTP endpoints, AWS data or service credentials were used.

| Users | Sent / planned | Failures | Missed | Valid/s | P50 ms | P95 ms | P99 ms | Start lag P95 ms | P95 incl. lag ms |
|---|---|---|---|---|---|---|---|---|---|
| 200 | 39446 / 40000 | 3 | 554 | 197.215 | 12.358 | 357.583 | 1425.305 | 1.942 | 396.468 |
| 500 | 75356 / 100000 | 10 | 24644 | 375.626 | 948.963 | 2221.6 | 3141.156 | 545.68 | 2417.702 |
| 1000 | 50049 / 200000 | 97 | 149951 | 245.774 | 3710.773 | 5633.86 | 7810.904 | 616.049 | 5848.392 |

## Method and limits

Each level used a fresh GitHub hosted Ubuntu runner with Java 21 (900 MiB heap), HikariCP (maximum 20, 3 s timeout), loopback MySQL and Redis and a Python driver on that same host. The API used its benchmark profile and kept authentication, rate limiting, expense version checks and idempotency active. Kafka and mail were disabled. No external network latency was measured.

Each virtual user owns 1,000 initial expenses, one income and one budget. This holds the per-user history constant while increasing the database size. The levels ran on separate hosts and are single observations. There was a 60 second read warmup followed by 200 measured seconds. Each account schedules one operation per second with jitter, up to one outstanding at a time. The shuffled mix per 100 slots was 25 list, 20 detail, 15 dashboard, 10 analytics, 15 create, 8 update, 2 delete, 3 income and 2 budget. Slots more than one scheduling window behind were skipped. Refresh is unnecessary for these shorter tests.

Latency measures client time through response receipt. Percentiles use nearest rank for successful attempts. Lag measures delayed dispatch relative to the scheduled time. Missed slots never enter the latency distribution. Throughput includes final drain. Expected expense IDs, account owners, titles, amounts, categories, dates and versions were compared with all final rows. This does not independently validate derived aggregates.

| Users | CPU model | Cores | RAM MiB | MySQL | Redis | Final rows | Missing / extra / changed |
|---|---|---|---|---|---|---|---|
| 200 | INTEL(R) XEON(R) PLATINUM 8573C | 4 | 15982 | 8.0.46 | 7.4.12 | 205129 | 0 / 0 / 0 |
| 500 | AMD EPYC 9V74 80-Core Processor | 4 | 15983 | 8.0.46 | 7.4.12 | 509809 | 0 / 0 / 0 |
| 1000 | AMD EPYC 7763 64-Core Processor | 4 | 15983 | 8.0.46 | 7.4.12 | 1006415 | 0 / 0 / 0 |

## Resource observations

CPU was sampled every two seconds. Host utilization is a percentage of total capacity. Process usage is a percentage of one logical CPU, so it can exceed 100%. Sampled maxima may miss short spikes. JFR and Prometheus sampling add work.

| Users | Host mean / peak % | Java % | MySQL % | Redis % | Driver % | Peak Java RSS MiB | Pool active peak | Pool pending peak | GC cycles |
|---|---|---|---|---|---|---|---|---|---|
| 200 | 57.488 / 99.1 | 137.409 | 56.491 | 3.367 | 7.89 | 1067.809 | 20 | 159 | 343 |
| 500 | 95.579 / 99.8 | 191.243 | 124.901 | 5.307 | 14.658 | 1154.117 | 20 | 188 | 241 |
| 1000 | 91.271 / 100 | 223.17 | 87.191 | 3.746 | 12.84 | 1020.203 | 20 | 189 | 237 |

## Endpoint latency

| Operation | 200 users P95 / P99 ms | 500 users P95 / P99 ms | 1000 users P95 / P99 ms |
|---|---|---|---|
| page | 348.632 / 1479.994 | 2198.968 / 3133.795 | 5613.937 / 7726.938 |
| detail | 260.994 / 1391.616 | 2175.8 / 3134.065 | 5553.815 / 7855.241 |
| dashboard | 319.106 / 1265.193 | 2213.337 / 3052.394 | 5646.472 / 7440.765 |
| analytics | 414.819 / 1205.77 | 2241.457 / 3074.86 | 5728.42 / 7735.938 |
| create | 457.215 / 1600.385 | 2304.541 / 3308.065 | 5700.721 / 8089.569 |
| update | 443.129 / 1443.927 | 2284.751 / 3324.524 | 5667.74 / 7547.465 |
| delete | 575.888 / 1844.045 | 2250.229 / 3059.926 | 5626.544 / 8072.578 |
| income | 169.338 / 1445.729 | 2116.985 / 3009.387 | 5493.809 / 6936.466 |
| budget | 274.86 / 1311.211 | 2102.022 / 3120.705 | 5685.365 / 8060.234 |

## Profiling interpretation

**The clearest queue was HikariCP under high host CPU load.** At 500 and 1,000 users the application averaged over 19 of 20 connections in use. Increasing the pool could increase contention on these four-CPU hosts. First test reducing database calls per dashboard cache miss, holding the pool and workload constant.

| Users | Mean active | Mean pending | Mean acquisition ms | Pool timeouts | HTTP 401 / 500 | Error rate of sent | Missed share of planned |
|---|---:|---:|---:|---:|---:|---:|---:|
| 200 | 1.64 | 8.87 | 19.63 | 3 | 1 / 2 | 0.0076% | 1.385% |
| 500 | 19.64 | 185.26 | 205.38 | 10 | 8 / 2 | 0.0133% | 24.644% |
| 1,000 | 19.42 | 179.07 | 313.35 | 100 | 59 / 38 | 0.1938% | 74.9755% |

* At 200 users all three errors and 554 missed slots occurred in the first 20 seconds of mixed traffic. P95 fell from 1,945.56 ms in that window to 27.39 ms in the last. At 500 and 1,000 users the last windows still had P95 of 1,239.51 and 4,343.48 ms. The read warmup did not fully warm writes. Starting profiling after warmup may also affect the first window.
* The 1,000 user read warmup itself missed 29,262 slots and returned one 401 and one 500. The 500 user warmup missed 1,026 slots with no HTTP failures. At 200 users all warmup reads passed. Warmups are separate from the measured results.
* The counts of failed responses and acquisition timeouts move together. The authentication filter catches exceptions during session lookup, which could translate database failures into 401s. No trace tied each error to its specific cause. This benchmark did not inject an outage.
* MySQL recorded no InnoDB row lock waits, and Redis recorded no evictions. JVM pause totals from Micrometer were 0.941, 1.674 and 1.864 seconds respectively. Java Flight Recorder placed MySQL Connector/J first among sampled three-component leaf package prefixes across the three levels. This is CPU sampling, not a direct measure of time waiting on the database.
* With 500 users, COMMIT had the highest cumulative database time (345.57 s over 105,229 calls). The expense date-range SUM ran 110,660 times, examining 10,336,026 rows and accumulating 134.34 s. This query shape appears on several paths. The dashboard alone requests 12 monthly and 7 daily sums per miss. The recent-five query read and sorted a user's 1,018 rows in a representative plan. A deep page examined 520 entries to return 20. Date-range sums already used the composite index.
* Delayed client starts and skipped slots matter. Each client waited on the previous request. The load generator shared CPU with the server. Different CPU models, row counts and differing fractions of dispatched traffic preclude an exact capacity claim. All jobs completing means measurement and reconciliation succeeded, not that all HTTP calls passed.

## MySQL plans

These are post-load EXPLAIN ANALYZE samples on representative SELECTs for one account. They are diagnostic samples rather than endpoint timing or the exact SQL emitted by Hibernate. The companion JSON includes each plan, normalized SQL digests ranked by cumulative database time, JFR leaf samples, request counts by 20 second window, cache and connection metrics. SQL time overlaps across connections and cannot be added to JVM CPU usage.

### 200 users

**page**

```text
-> Limit/Offset: 20/500 row(s)  (cost=359 rows=20) (actual time=0.584..0.587 rows=20 loops=1)
    -> Index lookup on expenses using idx_expenses_user_date (user_id=2) (reverse)  (cost=359 rows=1026) (actual time=0.141..0.572 rows=520 loops=1)
```

**count**

```text
-> Aggregate: count(0)  (cost=206 rows=1) (actual time=0.16..0.16 rows=1 loops=1)
    -> Covering index lookup on expenses using idx_expenses_user_id (user_id=2)  (cost=103 rows=1026) (actual time=0.0114..0.124 rows=1026 loops=1)
```

**detail**

```text
-> Rows fetched before execution  (cost=0..0 rows=1) (actual time=76e-6..131e-6 rows=1 loops=1)
```

**daily**

```text
-> Aggregate: sum(expenses.amount)  (cost=21.6 rows=1) (actual time=0.104..0.104 rows=1 loops=1)
    -> Index lookup on expenses using idx_expenses_user_date (user_id=2, expense_date=DATE'2026-12-25')  (cost=16.8 rows=48) (actual time=0.019..0.0972 rows=48 loops=1)
```

**summary**

```text
-> Aggregate: sum(expenses.amount)  (cost=72.9 rows=1) (actual time=0.184..0.184 rows=1 loops=1)
    -> Index range scan on expenses using idx_expenses_user_date over (user_id = 2 AND '2026-11-26' <= expense_date <= '2026-12-25'), with index condition: ((expenses.user_id = 2) and (expenses.expense_date between '2026-11-26' and '2026-12-25'))  (cost=59.7 rows=132) (actual time=0.0314..0.173 rows=132 loops=1)
```

**analytics**

```text
-> Index range scan on expenses using idx_expenses_user_date over (user_id = 2 AND '2026-06-26' <= expense_date <= '2026-12-25'), with index condition: ((expenses.user_id = 2) and (expenses.expense_date between '2026-06-26' and '2026-12-25'))  (cost=261 rows=580) (actual time=0.0654..0.715 rows=580 loops=1)
```

**recent**

```text
-> Limit: 5 row(s)  (cost=359 rows=5) (actual time=1.22..1.22 rows=5 loops=1)
    -> Sort: expenses.expense_date DESC, expenses.created_at DESC, limit input to 5 row(s) per chunk  (cost=359 rows=1026) (actual time=1.22..1.22 rows=5 loops=1)
        -> Index lookup on expenses using idx_expenses_user_id (user_id=2)  (cost=359 rows=1026) (actual time=0.0681..1.06 rows=1026 loops=1)
```

**category**

```text
-> Aggregate: sum(expenses.amount)  (cost=59.3 rows=1) (actual time=0.228..0.228 rows=1 loops=1)
    -> Filter: (expenses.category = 'Food')  (cost=53.4 rows=59) (actual time=0.0378..0.216 rows=88 loops=1)
        -> Index range scan on expenses using idx_expenses_user_date over (user_id = 2 AND '2026-12-01' <= expense_date <= '2026-12-25'), with index condition: ((expenses.user_id = 2) and (expenses.expense_date between '2026-12-01' and '2026-12-25'))  (cost=53.4 rows=118) (actual time=0.0365..0.205 rows=118 loops=1)
```

### 500 users

**page**

```text
-> Limit/Offset: 20/500 row(s)  (cost=437 rows=20) (actual time=1.09..1.09 rows=20 loops=1)
    -> Index lookup on expenses using idx_expenses_user_date (user_id=2) (reverse)  (cost=437 rows=1018) (actual time=0.174..1.08 rows=520 loops=1)
```

**count**

```text
-> Aggregate: count(0)  (cost=204 rows=1) (actual time=0.16..0.16 rows=1 loops=1)
    -> Covering index lookup on expenses using idx_expenses_user_id (user_id=2)  (cost=103 rows=1018) (actual time=0.00829..0.126 rows=1018 loops=1)
```

**detail**

```text
-> Rows fetched before execution  (cost=0..0 rows=1) (actual time=50e-6..90e-6 rows=1 loops=1)
```

**daily**

```text
-> Aggregate: sum(expenses.amount)  (cost=19 rows=1) (actual time=0.0536..0.0537 rows=1 loops=1)
    -> Index lookup on expenses using idx_expenses_user_date (user_id=2, expense_date=DATE'2026-12-25')  (cost=15.4 rows=36) (actual time=0.015..0.0492 rows=36 loops=1)
```

**summary**

```text
-> Aggregate: sum(expenses.amount)  (cost=77.1 rows=1) (actual time=0.176..0.176 rows=1 loops=1)
    -> Index range scan on expenses using idx_expenses_user_date over (user_id = 2 AND '2026-11-26' <= expense_date <= '2026-12-25'), with index condition: ((expenses.user_id = 2) and (expenses.expense_date between '2026-11-26' and '2026-12-25'))  (cost=64.9 rows=122) (actual time=0.0328..0.167 rows=122 loops=1)
```

**analytics**

```text
-> Index range scan on expenses using idx_expenses_user_date over (user_id = 2 AND '2026-06-26' <= expense_date <= '2026-12-25'), with index condition: ((expenses.user_id = 2) and (expenses.expense_date between '2026-06-26' and '2026-12-25'))  (cost=304 rows=574) (actual time=0.102..0.825 rows=574 loops=1)
```

**recent**

```text
-> Limit: 5 row(s)  (cost=437 rows=5) (actual time=1.32..1.32 rows=5 loops=1)
    -> Sort: expenses.expense_date DESC, expenses.created_at DESC, limit input to 5 row(s) per chunk  (cost=437 rows=1018) (actual time=1.32..1.32 rows=5 loops=1)
        -> Index lookup on expenses using idx_expenses_user_id (user_id=2)  (cost=437 rows=1018) (actual time=0.0411..1.18 rows=1018 loops=1)
```

**category**

```text
-> Aggregate: sum(expenses.amount)  (cost=62.3 rows=1) (actual time=0.179..0.179 rows=1 loops=1)
    -> Filter: (expenses.category = 'Food')  (cost=56.9 rows=53.5) (actual time=0.0242..0.169 rows=86 loops=1)
        -> Index range scan on expenses using idx_expenses_user_date over (user_id = 2 AND '2026-12-01' <= expense_date <= '2026-12-25'), with index condition: ((expenses.user_id = 2) and (expenses.expense_date between '2026-12-01' and '2026-12-25'))  (cost=56.9 rows=107) (actual time=0.0235..0.159 rows=107 loops=1)
```

### 1000 users

**page**

```text
-> Limit/Offset: 20/500 row(s)  (cost=831 rows=20) (actual time=1.48..1.48 rows=20 loops=1)
    -> Index lookup on expenses using idx_expenses_user_date (user_id=4) (reverse)  (cost=831 rows=1009) (actual time=0.244..1.46 rows=520 loops=1)
```

**count**

```text
-> Aggregate: count(0)  (cost=203 rows=1) (actual time=0.196..0.196 rows=1 loops=1)
    -> Covering index lookup on expenses using idx_expenses_user_id (user_id=4)  (cost=102 rows=1009) (actual time=0.0109..0.16 rows=1009 loops=1)
```

**detail**

```text
-> Rows fetched before execution  (cost=0..0 rows=1) (actual time=60e-6..110e-6 rows=1 loops=1)
```

**daily**

```text
-> Aggregate: sum(expenses.amount)  (cost=16.6 rows=1) (actual time=0.0413..0.0414 rows=1 loops=1)
    -> Index lookup on expenses using idx_expenses_user_date (user_id=4, expense_date=DATE'2026-12-25')  (cost=14.8 rows=18) (actual time=0.0134..0.0375 rows=18 loops=1)
```

**summary**

```text
-> Aggregate: sum(expenses.amount)  (cost=106 rows=1) (actual time=0.195..0.196 rows=1 loops=1)
    -> Index range scan on expenses using idx_expenses_user_date over (user_id = 4 AND '2026-11-26' <= expense_date <= '2026-12-25'), with index condition: ((expenses.user_id = 4) and (expenses.expense_date between '2026-11-26' and '2026-12-25'))  (cost=95.8 rows=103) (actual time=0.0323..0.186 rows=103 loops=1)
```

**analytics**

```text
-> Index range scan on expenses using idx_expenses_user_date over (user_id = 4 AND '2026-06-26' <= expense_date <= '2026-12-25'), with index condition: ((expenses.user_id = 4) and (expenses.expense_date between '2026-06-26' and '2026-12-25'))  (cost=517 rows=559) (actual time=0.0972..0.969 rows=559 loops=1)
```

**recent**

```text
-> Limit: 5 row(s)  (cost=831 rows=5) (actual time=1.65..1.65 rows=5 loops=1)
    -> Sort: expenses.expense_date DESC, expenses.created_at DESC, limit input to 5 row(s) per chunk  (cost=831 rows=1009) (actual time=1.65..1.65 rows=5 loops=1)
        -> Index lookup on expenses using idx_expenses_user_id (user_id=4)  (cost=831 rows=1009) (actual time=0.055..1.49 rows=1009 loops=1)
```

**category**

```text
-> Aggregate: sum(expenses.amount)  (cost=87.3 rows=1) (actual time=0.157..0.157 rows=1 loops=1)
    -> Filter: (expenses.category = 'Food')  (cost=82.9 rows=44.5) (actual time=0.0283..0.149 rows=77 loops=1)
        -> Index range scan on expenses using idx_expenses_user_date over (user_id = 4 AND '2026-12-01' <= expense_date <= '2026-12-25'), with index condition: ((expenses.user_id = 4) and (expenses.expense_date between '2026-12-01' and '2026-12-25'))  (cost=82.9 rows=89) (actual time=0.0274..0.14 rows=89 loops=1)
```


