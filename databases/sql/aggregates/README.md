# Aggregates: COUNT, SUM, AVG, GROUP BY, HAVING, ROLLUP, string aggregation

Author: Animesh Kumar Dubey

An aggregate function turns many rows into one value: how many, how much in total, the
average, the smallest, the largest, or all the names joined into one string. `GROUP BY`
splits the rows into groups and returns **one row per group**; `HAVING` then filters the
groups. `ROLLUP`, `GROUPING SETS` and `CUBE` compute several groupings (detail rows,
subtotals, a grand total) in one query. The core is identical in all four databases; the
differences are `NULL` handling you have to know about, SQL Server's integer `AVG`, MySQL's
missing `GROUPING SETS`/`CUBE`, and four different names for string aggregation.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | `employees`, `orders`, `order_items`, `products` from [`../seed`](../seed), plus a `survey` table with missing scores |
| Checked results | [`expected.json`](expected.json); SQL Server's integer `AVG` is in [`expected.sqlserver.json`](expected.sqlserver.json) |

## How it works

The logical order of a grouped query is `FROM` → `WHERE` (rows) → `GROUP BY` → aggregates →
`HAVING` (groups) → `SELECT` → `ORDER BY`. That order explains the rules:

1. **Three counts**: `COUNT(*)` counts rows (20), `COUNT(col)` counts non-NULL values (19),
   `COUNT(DISTINCT col)` counts different non-NULL values (7 departments).
2. **No `GROUP BY`** means one group of all rows, so the query returns exactly one row, even
   over zero rows.
3. **`GROUP BY`** returns one row per distinct value; `NULL` forms its own group (Hugo). A
   selected column that is neither grouped nor aggregated is an error.
4. **`WHERE` versus `HAVING`**: `WHERE` filters rows before grouping and cannot use aggregates;
   `HAVING` filters groups after aggregation. Put every row-level condition in `WHERE`: it is
   clearer and lets the database discard rows early.
5. **Grouping by an expression** (year of a date, a `CASE` band). Repeating the expression is
   the portable form; only PostgreSQL, MySQL and Oracle 23ai accept the alias in `GROUP BY`.
6. **Conditional aggregation**: `COUNT(CASE WHEN status = 'delivered' THEN 1 END)` counts a
   subset in the same pass, which is also how pivots are written (see [`../pivot`](../pivot)).
7. **`NULL` in aggregates**: every aggregate except `COUNT(*)` skips `NULL`. `AVG` of
   4, NULL, 5, NULL, 3 is 4 (12 / 3), not 2.4 (12 / 5). Over no rows, `COUNT` is 0 and
   `SUM`/`AVG`/`MIN`/`MAX` are `NULL`.
8. **Integer `AVG`**: SQL Server returns the column's type, so the average quantity (1.84)
   comes back as 1. Cast to `DECIMAL` first.
9. **`ROLLUP (year, category)`** adds a subtotal per year and a grand total. The rolled-up
   column is `NULL` in those rows; `GROUPING(col)` is 1 there, which distinguishes a subtotal
   from a real `NULL` and is used for labels and sorting.
10. **`GROUPING SETS`** names exactly the groupings you want; **`CUBE`** produces all
    combinations (2ⁿ groupings for n columns).
11. **String aggregation** joins the names of each group into one value, in a fixed order.

The revenue figures in the rollup:

| order_year | category | revenue |
|---|---|---|
| 2024 | Books / Electronics / Home | 615 / 1780 / 3175 |
| 2024 | All categories | 5570 |
| 2025 | Books / Electronics / Home | 70 / 280 / 400 |
| 2025 | All categories | 750 |
| NULL | All categories | 6320 |

## Syntax side by side

| | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|
| Subtotals | `GROUP BY ROLLUP (a, b)` | `GROUP BY a, b WITH ROLLUP` | `GROUP BY ROLLUP (a, b)` | `GROUP BY ROLLUP (a, b)` (or legacy `WITH ROLLUP`) |
| `GROUPING SETS` | yes | no: `UNION ALL` of `GROUP BY`s | yes | yes |
| `CUBE` | yes | no: `UNION ALL` | yes | yes |
| `GROUPING(col)` | yes | yes (8.0+); in `ORDER BY` from 8.0.12 | yes (also `GROUPING_ID`) | yes (also `GROUPING_ID`) |
| String aggregation | `STRING_AGG(x, ', ' ORDER BY x)` | `GROUP_CONCAT(x ORDER BY x SEPARATOR ', ')` | `LISTAGG(x, ', ') WITHIN GROUP (ORDER BY x)` | `STRING_AGG(x, ', ') WITHIN GROUP (ORDER BY x)` (2017+) |
| String aggregation limit | none (1 GB) | `group_concat_max_len`, 1024 bytes by default, silently cut | 4000 bytes (32767 with extended strings), error unless `ON OVERFLOW TRUNCATE` | none for `NVARCHAR(MAX)` input, 8000 bytes otherwise (error) |
| `AVG` of an integer column | exact (numeric) | exact (decimal) | exact | **truncated to an integer** |
| Filtered aggregate | `COUNT(*) FILTER (WHERE ...)` or `CASE` | `CASE`, or `SUM(cond)` | `CASE`; `FILTER` from 23.26.1 (26ai) | `CASE` |
| Alias in `GROUP BY` | yes | yes | 23ai | no |
| Ungrouped column in `SELECT` | error (allowed if the table's PK is grouped) | error with `ONLY_FULL_GROUP_BY` (default) | ORA-00979 | error 8120 |
| Big counts | `COUNT` is `bigint` | `BIGINT` | `NUMBER` | `COUNT` is `INT`: use `COUNT_BIG` |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/aggregates DB=postgresql      # or mysql, oracle, sqlserver
make check LESSON=sql/aggregates                  # compare all four with the expected results
```

## When to use what

- `COUNT(*)` for "how many rows", `COUNT(col)` for "how many have a value", and
  `COUNT(DISTINCT col)` for "how many different values". Pick on purpose.
- Use `ROLLUP` for report subtotals instead of running the query once per level and gluing
  the results; it reads the data once and the totals always add up.
- Use conditional aggregation (`SUM(CASE ...)`) to turn rows into columns or to compute
  several filtered counts in one pass.
- When you need the aggregate *next to* every row instead of one row per group, use a window
  function instead of `GROUP BY` (see [`../partitionby`](../partitionby)).

## Common mistakes

- `COUNT(*)` in a `LEFT JOIN` report: unmatched rows count as 1. Count the right table's key,
  `COUNT(e.emp_id)`, to get 0.
- Treating `AVG` as "total / number of rows" when the column has `NULL`s, or forgetting that
  `SUM` over no rows is `NULL`, not 0.
- `AVG(int_column)` in SQL Server: the fraction is silently dropped.
- Putting row conditions in `HAVING` (works, but groups first and filters later) or aggregates
  in `WHERE` (an error).
- Joining a one-to-many table before summing a column of the "one" side: the sum is
  multiplied by the number of matching rows. Aggregate in a subquery first.
- Relying on `GROUP_CONCAT` in MySQL for long lists without raising `group_concat_max_len`.
- Sorting a `ROLLUP` result by the grouped column alone: the subtotal `NULL`s land first or
  last depending on the database. Sort by `GROUPING(col)` first.
