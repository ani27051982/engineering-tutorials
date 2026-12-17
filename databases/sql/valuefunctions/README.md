# Value functions: LAG, LEAD, FIRST_VALUE, LAST_VALUE, NTH_VALUE

Author: Animesh Kumar Dubey

A value function is a window function that returns a value from **another row** of the
window: `LAG` looks back, `LEAD` looks ahead, and `FIRST_VALUE`, `LAST_VALUE` and
`NTH_VALUE` pick a row out of the window **frame**. They answer "compared with what?"
questions: day-over-day change, the previous order of the same customer, growth since the
first day, the last known reading. Like the [ranking functions](../ranking) they need
`OVER (...)` and never collapse rows; unlike them, most of them depend on the frame, and the
default frame is the most common source of wrong answers in window SQL.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../seed`](../seed) (`daily_sales`, `orders`) and a small `sensor_readings` table with gaps |
| Checked results | [`expected.json`](expected.json), identical on all four databases |

## How it works

`LAG(expr, offset, default)` and `LEAD(expr, offset, default)` ignore the frame. They count
`offset` rows (default 1) back or forward in the window's `ORDER BY` inside the partition, and
return `default` (default `NULL`) when that row does not exist.

North's daily sales skip 4, 5 and 9 January, which shows the first trap:

| sale_date | amount | LAG(sale_date) | LAG(amount) | amount_change |
|---|---|---|---|---|
| 2025-01-02 | 135 | 2025-01-01 | 120 | 15 |
| 2025-01-03 | 110 | 2025-01-02 | 135 | -25 |
| 2025-01-06 | 150 | **2025-01-03** | 110 | 40 |

`LAG` means "previous row", not "previous day". If missing days must count as zero, generate
the calendar first (a recursive CTE or `generate_series`) and outer join the data to it.

`FIRST_VALUE`, `LAST_VALUE` and `NTH_VALUE` read the **frame**. When the window has an
`ORDER BY` and no frame clause, the frame is `RANGE BETWEEN UNBOUNDED PRECEDING AND CURRENT
ROW`, which ends at the current row:

| sale_date | amount | FIRST_VALUE | LAST_VALUE (default frame) | LAST_VALUE (whole partition) |
|---|---|---|---|---|
| 2025-01-01 | 120 | 120 | **120** | 160 |
| 2025-01-02 | 135 | 120 | **135** | 160 |
| 2025-01-07 | 160 | 120 | **160** | 160 |

So `LAST_VALUE` with the default frame is just the current row. Write the frame out:
`ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING`. `NTH_VALUE(amount, 2)` has the
same problem: on the first row the frame holds one row, so it returns `NULL`.

`IGNORE NULLS` makes the function skip `NULL` values: `LAST_VALUE(x) IGNORE NULLS` over a
running frame is "the last known value" (fill forward), `LAG(x) IGNORE NULLS` is "the previous
non-NULL value". Where it is missing, the counting trick does the same: `COUNT(x) OVER (ORDER BY
day)` only counts non-NULL values, so every NULL row lands in the group of the last known value,
and `MAX(x) OVER (PARTITION BY that_group)` returns it.

## Syntax side by side

| | PostgreSQL 17 | MySQL 8.4 | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| `LAG` / `LEAD` with offset and default | yes | yes | yes | yes |
| `FIRST_VALUE` / `LAST_VALUE` | yes | yes | yes | yes |
| `NTH_VALUE(x, n)` | yes | yes | yes | **no**: `ROW_NUMBER()` in a CTE, then `MAX(CASE WHEN rn = n THEN x END)` |
| `NTH_VALUE ... FROM LAST` | no (reverse the `ORDER BY`) | no (`FROM FIRST` only, `FROM LAST` raises an error) | yes | no |
| `IGNORE NULLS` | no (counting trick) | parsed, then rejected: "doesn't yet support" (counting trick) | yes, all five functions; `LAG(x IGNORE NULLS)` or `LAG(x) IGNORE NULLS` | yes (2022+): `LAG(x) IGNORE NULLS OVER (...)`, also `LEAD`, `FIRST_VALUE`, `LAST_VALUE` |
| Named window `WINDOW w AS (...)` | yes | yes | yes (21c+) | yes (2022+, compatibility level 160) |
| Days between two dates | `d2 - d1` | `DATEDIFF(d2, d1)` (`d2 - d1` is NOT days) | `d2 - d1` | `DATEDIFF(day, d1, d2)` |
| Date literal | `DATE '2025-01-03'` | `DATE '2025-01-03'` | `DATE '2025-01-03'` | `'2025-01-03'` (converted) |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/valuefunctions DB=postgresql      # or mysql, oracle, sqlserver
make check LESSON=sql/valuefunctions                  # compare all four with expected.json
```

## When to use it

- Change against the previous period, time since the previous event, "is this row
  different from the last one" (`LAG`), and the mirror questions with `LEAD`.
- A baseline for every row: growth since the first day (`FIRST_VALUE`), share of the final
  value (`LAST_VALUE` over the whole partition).
- Filling gaps in sparse data (`IGNORE NULLS` or the counting trick).
- They replace a self-join on "the row with the greatest date below mine", which is harder to
  read and usually much slower.

## Common mistakes

- `LAST_VALUE` or `NTH_VALUE` without an explicit frame: the default frame stops at the
  current row. Always write `ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING`.
- Reading `LAG` as "yesterday": it is the previous row. With gaps in the data, compare the
  dates too, or join to a calendar.
- Filtering in `WHERE` and expecting `LEAD` to still see the filtered-out rows: `WHERE` runs
  first, so the window only holds the rows that are left. Filter in an outer query instead
  when the neighbours must come from the full table.
- No tie-breaker in the window's `ORDER BY` (two orders on one day): the "previous" row is
  then arbitrary. Add the key, here `order_id`.
- A frame of `RANGE` with duplicate `ORDER BY` values: all peers share one frame end, so
  `LAST_VALUE` returns the last peer, not the current row. Use `ROWS` when you mean rows.
- Subtracting dates in MySQL with `-`: it subtracts numbers like 20240202 - 20240115. Use
  `DATEDIFF`.
