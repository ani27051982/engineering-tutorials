# generate_series: numbers, dates, calendars and filling gaps

Author: Animesh Kumar Dubey

`generate_series(start, stop [, step])` returns a set of rows, so it can be used in `FROM`
like a table. With integers or `numeric` it produces a list of numbers; with timestamps and
an interval step it produces a calendar. That is how PostgreSQL fills gaps in time series,
builds report grids that include empty periods, and creates test data, all without a
helper table. The shared `daily_sales` table has missing days for the North region, which
the lesson finds and fills.

| Script | [`postgresql.sql`](postgresql.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (daily_sales) plus a generated `sensor_readings` table |
| Checked results | [`expected.json`](expected.json) |

## How it works

| Call | Rows |
|---|---|
| `generate_series(1, 5)` | 1, 2, 3, 4, 5 (both ends included) |
| `generate_series(10, 0, -3)` | 10, 7, 4, 1 |
| `generate_series(5, 1)` | none: the default step 1 points away from 1 |
| `generate_series(0, 1, 0.25)` | 0, 0.25, 0.5, 0.75, 1 (`numeric`, exact) |
| `generate_series(DATE '2025-01-01', DATE '2025-01-10', interval '1 day')` | ten `timestamptz` values, midnight in the session's time zone: cast with `::date` |
| `generate_series(ts1, ts2, interval '1 day', 'Europe/London')` | PostgreSQL 16+: steps computed in that time zone |

### Filling gaps

```sql
SELECT g.d::date AS day, COALESCE(s.amount, 0) AS amount
FROM generate_series(DATE '2025-01-01', DATE '2025-01-10', interval '1 day') g(d)
LEFT JOIN daily_sales s ON s.sale_date = g.d::date AND s.region = 'North';
```

The generated calendar is the driving table; the real data is joined to it. Every day
appears, and `COALESCE` turns a missing day into 0. Cross join the calendar with the list
of regions (or products, or sensors) to get one row per day per group. This also fixes
moving averages: `ROWS BETWEEN 2 PRECEDING` over data with gaps silently averages days that
are far apart; the lesson shows both results.

### Date arithmetic traps

- Each step adds the interval to the previous value. Monthly steps from 31 January give
  31 Jan, 28 Feb, 28 Mar, 28 Apr: once February clips the day it never comes back. Compute
  `start + (n - 1) * interval '1 month'` from an integer series, or step through first days
  of months with `date_trunc('month', ...)`.
- With `timestamptz`, `interval '1 day'` is calendar arithmetic in the session time zone.
  Across a daylight saving change in another zone you get the wrong local time unless you
  pass that zone as the fourth argument (PostgreSQL 16+). The lesson sets `TimeZone = 'UTC'`
  so its output does not depend on the server.

## Comparison with the other databases

| | PostgreSQL | MySQL 8.4 | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| Number series | `generate_series(1, n)` | recursive CTE | `CONNECT BY LEVEL <= n` or recursive CTE | `GENERATE_SERIES(1, n)` (2022+, column `value`) |
| Date series | `generate_series(d1, d2, interval)` | recursive CTE with `+ INTERVAL 1 DAY` | `d1 + LEVEL - 1` with `CONNECT BY` | `DATEADD(day, value, d1)` over `GENERATE_SERIES` |
| Default recursion limit | none needed | `cte_max_recursion_depth` = 1000 | none for `CONNECT BY` | `MAXRECURSION` 100 for CTEs |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=postgresql/generateseries DB=postgresql
make check LESSON=postgresql/generateseries
```

## When to use it

- Reports and charts that must show empty days, hours or months.
- Detecting missing data (anti-join against a generated calendar).
- Generating deterministic test data in one `INSERT ... SELECT`.
- For a large permanent calendar with holidays and fiscal periods, a real calendar table is
  still better: it can carry attributes and be indexed.

## Common mistakes

- Forgetting that a date series returns `timestamptz`, then comparing it with a `date` column in
  a way that prevents index use or misses rows. Cast once: `g.d::date`.
- Monthly series that start on the 29th, 30th or 31st.
- Generating `timestamptz` series without thinking about the session time zone.
- Putting a condition on the joined data (the right side of the `LEFT JOIN`) in `WHERE`, which
  turns the filled gaps back into missing rows; put it in the `ON` clause.
- Using `generate_series` in the `SELECT` list with two different lengths and expecting a
  cross product: since PostgreSQL 10 they run in lockstep.
