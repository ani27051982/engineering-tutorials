# Window function patterns: top N per group, latest row, percent of total, duplicates, gaps and islands, medians

Author: Animesh Kumar Dubey

The [ranking](../ranking) and [value](../valuefunctions) lessons teach the window functions
one by one. This lesson is the set of recipes built from them that show up in almost every
reporting job and SQL interview: the top N rows of every group, the latest row per key, each
row's share of a total, finding and deleting duplicates, finding runs and holes in a sequence
of dates, running totals that restart, and medians. Most of them rest on one fact: **window
functions are computed after `WHERE`, `GROUP BY` and `HAVING`**, so you compute the window in
a CTE or subquery and filter it in the outer query.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../seed`](../seed) (`employees`, `orders`, `order_items`, `daily_sales`) and a small `contacts` table with duplicate emails |
| Checked results | [`expected.json`](expected.json), identical on all four databases |

## How it works

**Top N per group.** `ROW_NUMBER() OVER (PARTITION BY dept_id ORDER BY salary DESC, emp_id)`
in a CTE, then `WHERE rn <= 2` outside. Writing `WHERE ROW_NUMBER() OVER (...) <= 2` directly
is an error in all four databases (the script proves it with `-- expect-error`). Snowflake,
BigQuery, DuckDB, Teradata and Oracle from 26ai have a `QUALIFY` clause for exactly this;
PostgreSQL, MySQL and SQL Server do not. Swap `ROW_NUMBER` for `RANK` to keep everyone tied at the cut-off:

| dept_id | first_name | salary | ROW_NUMBER | RANK |
|---|---|---|---|---|
| 6 | Meera | 150000 | 1 | 1 |
| 6 | Priya | 120000 | 2 | 2 |
| 6 | Arjun | 120000 | 3 (dropped by `rn <= 2`) | 2 (kept by `rnk <= 2`) |

The other idiom is a **lateral join**: for each department, a subquery with `ORDER BY ... LIMIT 2`.
When an index delivers the rows of one department already sorted, it stops after two of them
instead of numbering every employee, so it wins for "latest 5 of millions of rows per customer".
Whether it stops early depends on the database. Measured with 100,000 employees in 20
departments of 5,000:

| Database | Rows read per department | Index and query it needs |
|---|---|---|
| PostgreSQL 17 | 3 | `(dept_id, salary)` is enough; the tie-breaker is sorted afterwards |
| SQL Server 2022 | 2 | `(dept_id, salary DESC, emp_id)`; without `emp_id` it sorts the group |
| MySQL 8.4 | 2, or all 5,000 | the same index, and `ORDER BY e.dept_id, e.salary DESC, e.emp_id` inside the subquery; without `e.dept_id` it reads all 5,000 |
| Oracle 23.26 | 2, or all 5,000 | as MySQL: the same index, and `e.dept_id` as the first `ORDER BY` column inside the subquery; without it Oracle reads and sorts the group, even with an index hint |

**Latest record per key** is top 1 per group with the newest row first:
`ROW_NUMBER() OVER (PARTITION BY customer_id ORDER BY order_date DESC, order_id DESC) = 1`.

**Percent of total** puts a window over an aggregate: `SUM(SUM(revenue)) OVER ()` is the grand
total of the grouped rows, so `100.0 * SUM(revenue) / SUM(SUM(revenue)) OVER ()` is each
group's share in one pass. `OVER (PARTITION BY category)` gives the share inside a category.

**Duplicates.** `GROUP BY email HAVING COUNT(*) > 1` tells you *which values* are duplicated.
`ROW_NUMBER() OVER (PARTITION BY email ORDER BY contact_id)` tells you *which rows* are the
extra copies (`rn > 1`) while keeping every column, and those are the rows to delete.

**Gaps and islands.** North has sales on 1 to 3, 6 to 8 and 10 to 14 January. Subtract the
row number from the date and every day of an unbroken run gets the same value:

| sale_date | ROW_NUMBER | sale_date minus ROW_NUMBER days |
|---|---|---|
| 2025-01-01 | 1 | 2024-12-31 |
| 2025-01-02 | 2 | 2024-12-31 |
| 2025-01-03 | 3 | 2024-12-31 |
| 2025-01-06 | 4 | **2025-01-02** |
| 2025-01-07 | 5 | 2025-01-02 |

Group by that value and you get one row per island (first day, last day, length, total).
The gaps are where `LEAD(sale_date)` is more than one day ahead.

**Running total that resets** is `SUM(x) OVER (PARTITION BY group ORDER BY ... ROWS
UNBOUNDED PRECEDING)`: the partition is the reset. The group can be computed, for example the
island key above, so the total restarts after every gap.

**Median and percentiles.** `PERCENTILE_CONT(p)` interpolates (the median of 100 000 and
110 000 is 105 000); `PERCENTILE_DISC(p)` returns a value that exists in the data. MySQL has
neither: the script builds the median from `ROW_NUMBER` and `COUNT(*) OVER`, and a general
percentile from the position `1 + p * (n - 1)`, exactly the formula `PERCENTILE_CONT` uses.

## Syntax side by side

| | PostgreSQL 17 | MySQL 8.4 | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| Filter on a window result | CTE or subquery (no `QUALIFY`) | same | same; `QUALIFY` from 26ai | CTE or subquery (no `QUALIFY`) |
| Lateral top N | `CROSS JOIN LATERAL (... LIMIT n)` | `CROSS JOIN LATERAL (... LIMIT n)` (8.0.14+) | `CROSS APPLY` or `CROSS JOIN LATERAL (... FETCH FIRST n ROWS ONLY)` | `CROSS APPLY (SELECT TOP (n) ...)` |
| Latest row per key shortcut | `DISTINCT ON (key) ... ORDER BY key, date DESC` | none | `MAX(x) KEEP (DENSE_RANK LAST ORDER BY date)` | `TOP (1) WITH TIES ... ORDER BY ROW_NUMBER() OVER (...)` |
| Delete duplicates | `DELETE ... WHERE id IN (subquery with ROW_NUMBER)`; no key: `ctid` | same (the window forces the derived table to be materialised, avoiding error 1093); no key: copy to a new table | same; no key: `ROWID` | `WITH d AS (... ROW_NUMBER ...) DELETE FROM d WHERE rn > 1` (works without a key) |
| Date minus n days | `d - n` | `DATE_SUB(d, INTERVAL n DAY)` | `d - n` | `DATEADD(day, -n, d)` |
| `PERCENTILE_CONT` / `_DISC` | aggregate only (`WITHIN GROUP` + `GROUP BY`) | **none** (window workaround) | aggregate and analytic; also `MEDIAN(x)` | window only (`OVER` required; add `DISTINCT`) |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/windowpatterns DB=postgresql      # or mysql, oracle, sqlserver
make check LESSON=sql/windowpatterns                  # compare all four with expected.json
```

## When to use it

- `ROW_NUMBER` in a CTE is the general answer for "one or N rows per group" and works the same
  everywhere. Prefer the lateral join when N is small, groups are big and the plan shows that it
  stops after N rows (see the table above).
- A window over an aggregate replaces a second query or a join back to a totals subquery.
- Gaps and islands answers "longest streak", "sessions from click logs", "periods when a sensor
  was offline" and "consecutive months a customer paid".
- For medians on MySQL, or on huge tables where an exact percentile is too slow, consider
  computing it in the application or with an approximate function (`approx_percentile` style
  functions exist in Oracle as `APPROX_PERCENTILE` and in SQL Server 2022 as
  `APPROX_PERCENTILE_CONT`).

## Common mistakes

- `WHERE rn <= 2` in the same `SELECT` that computes `rn`: the window does not exist yet. Use a
  CTE or subquery.
- `ROW_NUMBER` without a tie-breaker: the "top 2" changes from run to run when salaries tie.
- `ROW_NUMBER` when ties should stay: use `RANK` or `DENSE_RANK` for "top 2 salaries".
- Deleting duplicates with `GROUP BY` alone: it tells you the value, not which physical rows to
  remove. Decide which copy to keep (lowest id, newest timestamp) and put that in the
  window's `ORDER BY`.
- Gaps and islands on data with duplicate dates: the row number then advances twice on one
  day and splits the island. Use `DENSE_RANK` or deduplicate the dates first.
- A running total with the default frame (`RANGE`): rows with the same `ORDER BY` value all
  get the same total. Write `ROWS UNBOUNDED PRECEDING`.
- Integer division in a hand-written median: `(n + 1) / 2` truncates in PostgreSQL and SQL
  Server. Divide by `2.0`.
