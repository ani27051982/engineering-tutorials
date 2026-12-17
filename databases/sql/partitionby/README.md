# PARTITION BY and window frames: running totals, moving averages, share of total

Author: Animesh Kumar Dubey

Put `OVER (...)` after an aggregate such as `SUM` or `AVG` and it becomes a **window
function**: it is computed over a set of rows related to the current row, and every row is
kept. `PARTITION BY` splits the rows into groups the way `GROUP BY` does, but without
collapsing them, so a row can be compared with its group's total or average in the same
query. `ORDER BY` inside `OVER` orders each partition, and the **frame** (`ROWS` or
`RANGE BETWEEN ... AND ...`) chooses which rows of the partition are aggregated for the
current row: everything, everything so far (a running total), or the last few (a moving
average). All four databases support this; SQL Server's `RANGE` frames are limited, and the
default frame surprises everyone once.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | `employees` (two salary ties in department 6) and `daily_sales` (North misses 4, 5 and 9 January) from [`../seed`](../seed) |
| Checked results | [`expected.json`](expected.json), identical on all four databases |

## How it works

```
aggregate(expr) OVER (
    PARTITION BY dept_id                                  -- which rows form the group
    ORDER BY salary, emp_id                               -- order inside the group
    ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW      -- the frame: which rows count
)
```

1. **`GROUP BY` versus `PARTITION BY`**: 2 rows (one per department) versus 9 rows, each
   with its department's headcount, average and top salary alongside.
2. **Share of total**: `salary / SUM(salary) OVER (PARTITION BY dept_id)`; `OVER ()` is the
   whole result.
3. **Running total**: `ORDER BY sale_date ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW`,
   restarting for each region.
4. **`ROWS` versus `RANGE`, and the default frame.** Department 6 ordered by salary:

   | first_name | salary | no `ORDER BY` | `ORDER BY salary` (default frame) | `ROWS ...` |
   |---|---|---|---|---|
   | Sara | 95000 | 580000 | 190000 | 95000 |
   | Fatima | 95000 | 580000 | 190000 | 190000 |
   | Priya | 120000 | 580000 | 430000 | 310000 |
   | Arjun | 120000 | 580000 | 430000 | 430000 |
   | Meera | 150000 | 580000 | 580000 | 580000 |

   Without `ORDER BY` the frame is the whole partition. With `ORDER BY` and no frame, the
   default is `RANGE BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW`, and `RANGE` includes every
   **peer** (row with the same `ORDER BY` value), so tied rows share a total. `ROWS` counts
   physical rows, which is what a running total means, but then the `ORDER BY` must be unique.
5. **Moving average over 3**: `ROWS BETWEEN 2 PRECEDING AND CURRENT ROW` is "the last 3
   rows", which after a gap spans more than 3 days; `RANGE BETWEEN INTERVAL '2' DAY
   PRECEDING AND CURRENT ROW` is "the last 3 calendar days". On 6 January North's two
   averages are 131.67 (6, 3 and 2 January) and 150 (6 January only).
6. **`RANGE` with a numeric offset** looks both ways: how many colleagues earn within 10000.
7. **Filtering on a window result** needs a subquery or CTE: window functions run after
   `WHERE`, `GROUP BY` and `HAVING`, so `WHERE x > AVG(x) OVER (...)` is an error.
8. **Window over `GROUP BY`**: `SUM(SUM(amount)) OVER ()` totals the groups for a percentage.
9. **Named windows**: `WINDOW w AS (...)` and `OVER w`.

## Syntax side by side

| | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|
| Aggregate window functions | yes | 8.0+ | yes | yes (frames 2012+) |
| `ROWS BETWEEN n PRECEDING AND m FOLLOWING` | yes | yes | yes | yes |
| `RANGE` with `UNBOUNDED` / `CURRENT ROW` | yes | yes | yes | yes |
| `RANGE` with a numeric offset | `RANGE BETWEEN 10000 PRECEDING ...` | yes | yes | **no** (correlated subquery) |
| `RANGE` with a date interval | `INTERVAL '2 days' PRECEDING` | `INTERVAL 2 DAY PRECEDING` | `INTERVAL '2' DAY PRECEDING` or `2 PRECEDING` | **no** |
| `GROUPS` frames | yes (11+) | no | 21c+ | no |
| Frame exclusion (`EXCLUDE CURRENT ROW` ...) | yes | no | 21c+ | no |
| Default frame with `ORDER BY` | `RANGE UNBOUNDED PRECEDING` | same | same | same |
| `WINDOW w AS (...)` | yes | yes | 21c+ | 2022 (compatibility level 160) |
| `COUNT(DISTINCT x) OVER (...)` | no | no | yes | no |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/partitionby DB=postgresql      # or mysql, oracle, sqlserver
make check LESSON=sql/partitionby                  # compare all four with expected.json
```

## When to use it

- A row compared with its group (above the department average, share of the region's total)
  without a self-join or a correlated subquery.
- Running totals, year-to-date figures and moving averages.
- Detail rows and totals in one result, e.g. a report line and its percentage of the whole.
- Use `GROUP BY` instead when you only need one row per group.
- The ranking functions (`ROW_NUMBER`, `RANK` ...) are in [`../ranking`](../ranking), and
  `LAG`, `LEAD`, `FIRST_VALUE`, `LAST_VALUE` in [`../valuefunctions`](../valuefunctions).

## Common mistakes

- Writing `SUM(x) OVER (ORDER BY d)` and getting the default `RANGE` frame: duplicates in `d`
  share one total. Write `ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW` explicitly. In SQL
  Server the default `RANGE` frame is also slower (it spools to disk), another reason to say `ROWS`.
- A `ROWS` frame over a non-unique `ORDER BY`: tied rows come in an arbitrary order and the
  totals change between runs. Add a tie-breaker.
- `ROWS BETWEEN 2 PRECEDING` called a "3-day" average over data with missing days. Use a
  `RANGE` interval, or fill the missing days first (see [`../ctes`](../ctes)).
- `LAST_VALUE(x) OVER (ORDER BY d)` returning the current row's value: the same default frame
  ends at the current row (see [`../valuefunctions`](../valuefunctions)).
- Using a window function in `WHERE`, `GROUP BY` or `HAVING`: wrap the query and filter outside.
- Integer division in a percentage (`100 * int_col / SUM(int_col) OVER ()` is truncated in
  PostgreSQL and SQL Server): multiply by `100.0` or cast first.
