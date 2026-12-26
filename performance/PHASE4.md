# Phase 4 · Smart Expense Manager performance comparisons

[Dashboard comparison](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51920084191) · [SQL comparisons](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51920226301) · [Analytics and budget comparisons](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51920967216) · [Raw summaries](phase4-results.json)

**Keep the changes isolated pending reliability work.** The dashboard probe returned matching financial output with 27 versus 9 SELECTs per authenticated miss and hit pair. The grouped code completed more valid requests per second in both stress comparisons, but failures increased from 40 to 47 and 27 to 37. Error rates among sent requests rose from 0.161% to 0.170% and from 0.095% to 0.125%. Pool timeouts increased in both comparisons. The first pair also had worse P99 latency. No result here establishes production capacity.

The original comparison jobs succeeded, but the H2 fixture in the initial suite omitted a creation timestamp. The [corrected suite](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51920399709) passed 54 tests. The [first endpoint build](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51920637862) failed compilation when the daily query replaced a monthly method. Restoring both methods yielded 56 passing tests including 16 MySQL tests on the [final combined build](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51920967216). Its application commit is 66944c34de7067c6a77ba8f130339f4fe727fc16. The 500-user comparisons isolate the dashboard change only. The final build was checked for analytics and budget performance separately.

## Dashboard

Each pair ran the same driver and separate disposable MySQL and Redis instances on the same runner. Pair 1 executed the control first. Pair 2 executed the grouped query implementation first. The control for this comparison was f9efe1674023c5789da48e44b2c96b2967ebcdf5. Only the dashboard code changed in the candidate.

| Pair | Build | CPU | SELECTs per miss + hit | Miss P50 ms | Miss P95 ms | Hit P50 ms | Hit P95 ms |
|---|---|---|---|---|---|---|---|
| 1 | base | AMD EPYC 9V45 96-Core Processor | 27 | 24.125 | 28.596 | 5.461 | 7.303 |
| 1 | grouped | AMD EPYC 9V45 96-Core Processor | 9 | 14.317 | 20.209 | 4.509 | 6.916 |
| 2 | base | INTEL(R) XEON(R) PLATINUM 8573C | 27 | 24.329 | 31.055 | 4.129 | 6.219 |
| 2 | grouped | INTEL(R) XEON(R) PLATINUM 8573C | 9 | 15.216 | 18.712 | 3.543 | 5.012 |

The probe excludes 40 warmup pairs and times 40 more pairs. It evicts one account dashboard key before each miss, then immediately reads again. SELECT counts are global MySQL Com_select deltas across pairs, including authentication. For each account the two responses matched. The two builds produced the same financial summary digest over 80 accounts after omitting recent transactions, whose generated timestamps and ordering can vary. The driver checked ownership of recent transactions separately.

| Pair | Build | Sent | Missed | 401 | 500 | Valid/s | P50 ms | P95 ms | P99 ms | Dashboard P95 ms | Avg pool wait ms | Pool timeouts | Host CPU % |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 1 | base | 24849 | 25151 | 25 | 15 | 244.163 | 1732.374 | 3351.923 | 4391.526 | 3304.029 | 310.73 | 42 | 98.334 |
| 1 | grouped | 27667 | 22333 | 31 | 16 | 272.403 | 1488.172 | 3125.154 | 4509.437 | 3062.432 | 278.86 | 48 | 98.31 |
| 2 | base | 28526 | 21474 | 11 | 16 | 281.049 | 1412.549 | 3140.44 | 4470.208 | 3064.218 | 272.27 | 28 | 98.472 |
| 2 | grouped | 29653 | 20347 | 21 | 16 | 292.233 | 1359.238 | 2971.505 | 4325.633 | 2853.282 | 260.87 | 39 | 98.518 |

500 clients and 500,000 initial expenses per build. 60 seconds of read warmup then 100 measured seconds at one scheduled request per user per second. Each user sends at most one request at a time. Overdue slots are skipped. The target mix is 75% reads and 25% writes. Percentiles are nearest rank for successful requests. Valid/s includes final drain. The JSON includes missed slots, failures, dispatch lag, warmup and final reconciliation. Missed slots are excluded from latency. All four final expense sets reconciled. A profile and the load generator shared each host. These are short CI measurements with no public network, production traffic or AWS resources.

## Separate endpoint tests

The control here already contains the dashboard change (304cf691603aa86bee27d4d797518ca9036b0628). Each of the following paths was exercised independently. The analytics calculation now returns a sum and transaction count per date. The monthly budget list uses a database join scoped to the user and month when there are at least two budgets. Single budget and unfiltered history requests retain their prior logic.

| Pair | Build | Endpoint | SELECTs/call | P50 ms | P95 ms | P99 ms |
|---|---|---|---|---|---|---|
| 1 | base | analytics | 7 | 12.133 | 16.519 | 19.85 |
| 1 | base | single | 4 | 4.435 | 6.193 | 8.479 |
| 1 | base | multiple | 13 | 8.902 | 16.113 | 20.329 |
| 1 | grouped | analytics | 7 | 10.789 | 15.107 | 21.376 |
| 1 | grouped | single | 4 | 4.496 | 5.733 | 7.148 |
| 1 | grouped | multiple | 4 | 4.394 | 7.029 | 10.028 |
| 2 | base | analytics | 7 | 14.954 | 23.985 | 33.265 |
| 2 | base | single | 4 | 5.935 | 9.741 | 18.801 |
| 2 | base | multiple | 13 | 8.571 | 9.782 | 10.88 |
| 2 | grouped | analytics | 7 | 11.537 | 16.332 | 18.08 |
| 2 | grouped | single | 4 | 4.855 | 6.522 | 7.992 |
| 2 | grouped | multiple | 4 | 5.627 | 7.58 | 9.06 |

200 accounts with 1,000 expenses each. For each path, 100 warmups then 100 measured sequential authenticated calls over new loopback connections. Analytics was forced to miss Redis. Each monthly budget list had one or ten categories with spending in one. The normalized response digests excluded budget IDs and sorted by category. Timing includes HTTP response transfer. These are endpoint tests, not another mixed stress run.

## SQL alternatives

| Case | Original median ms | Alternative median ms | Original P95 ms | Alternative P95 ms |
|---|---|---|---|---|
| daily_totals_and_counts | 5.0587 | 1.6874 | 5.2709 | 1.9121 |
| budgets_1 | 0.3344 | 0.3967 | 0.3561 | 0.4165 |
| budgets_10 | 3.3411 | 0.4107 | 3.4072 | 0.4443 |
| page_20 | 0.4832 | 0.5459 | 0.5101 | 0.5877 |
| page_500 | 0.7977 | 0.5334 | 0.8238 | 0.5594 |
| recent | 1.0222 | 0.3661 | 1.0636 | 0.3886 |
| insert_100 | 3.0964 | 3.278 | 14.8046 | 70.886 |

On 100,000 rows, 100 alternating matched pairs after 10 warmups. The Python client checks equal query results. Daily totals compare fetching rows and aggregating in Python with grouping in SQL. Budget comparisons use per-category versus grouped sums. Pagination compares OFFSET with an already known cursor on date and ID. Index reads compare ignoring versus allowing the extra index on the same table. Inserts compare two table copies with identical starting rows and no foreign keys. The candidate adds (user_id, expense_date, created_at, id).

### Decisions

* Keep monthly and daily aggregation on the branch. The dashboard performs seven repository calls on a cache miss, down from 25. Missing dates and months retain zero values. The comparison preserved the current full calendar month semantics.
* Keep the monthly multi-budget optimization. The budget response with ten categories used 4 SELECTs versus 13. The single-budget path still uses four. The first single-budget median rose from 4.435 to 4.496 ms even though the query path was unchanged. Unfiltered histories remain a candidate for future batching.
* Keep daily analytics aggregation on the branch. It avoids loading individual expense objects for the daily calculation. Both P95s fell, though the first P99 rose from 19.85 to 21.376 ms.
* Defer the latest-expense index. It cut median read time but raised insert batch P95 from 14.8046 to 70.886 ms in this SQL test. The cursor helped at offset 500 and lost at offset 20. Preserve the existing numbered page API.
* Keep the pool at 20 and the current cache policy while investigating overload. Mean host CPU exceeded 98% during both stress comparisons. No evidence here establishes that additional database connections would help. The unchanged cache-hit path is a useful indicator of timing variation. Test cache correctness and dependency failure handling separately before any rollout.

Reproduce by rerunning the linked GitHub Actions runs on their original commits. The workflows target only the phase branch. The dashboard workflow also supports a suite-only commit and endpoint-only comparisons through its commit message conditions. JDK 21, MySQL 8 and Redis 7 run locally in CI. New runs can use different hardware.
