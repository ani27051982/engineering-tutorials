# Ranking functions: ROW_NUMBER, RANK, DENSE_RANK, NTILE, PERCENT_RANK, CUME_DIST

Author: Animesh Kumar Dubey

A ranking function gives every row a number based on its position in an ordered
window. All six are **window functions**: they need `OVER (ORDER BY ...)`, may take
`PARTITION BY` to restart in every group, and never collapse rows the way `GROUP BY`
does. They differ in one thing: **what happens to ties**.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../seed`](../seed) (employees, two salary ties) |
| Checked results | [`expected.json`](expected.json), identical on all four databases |

## How ties are numbered

Employees by salary, highest first (Meera and Tom both earn 150 000, Priya and Arjun 120 000):

| first_name | salary | ROW_NUMBER | RANK | DENSE_RANK |
|---|---|---|---|---|
| Asha | 250000 | 1 | 1 | 1 |
| … | … | … | … | … |
| Meera | 150000 | 5 | 5 | 5 |
| Tom | 150000 | 6 | 5 | 5 |
| Priya | 120000 | 7 | **7** | **6** |
| Arjun | 120000 | 8 | 7 | 6 |

- `ROW_NUMBER()` is always 1, 2, 3 … Tied rows get an **arbitrary** order unless the
  `ORDER BY` has a tie-breaker (here `emp_id`). Use it to pick exactly one row per group.
- `RANK()` gives ties the same number and **skips** the next ones (1, 2, 2, 4), like a
  sports table.
- `DENSE_RANK()` gives ties the same number and **does not skip** (1, 2, 2, 3). Use it for
  "the second highest salary" questions.
- `NTILE(n)` deals the ordered rows into `n` buckets of nearly equal size; the first buckets
  take the extra rows (20 employees into 3 buckets: 7, 7, 6).
- `PERCENT_RANK()` = (rank − 1) / (rows − 1), from 0 to 1. `CUME_DIST()` = share of rows at or
  before this one, ties included, from 1/rows to 1.

## Syntax side by side

The functions are standard SQL and are spelled the same everywhere. Only the edges differ:

| | PostgreSQL | MySQL 8 | Oracle | SQL Server |
|---|---|---|---|---|
| All six functions | yes | yes (8.0+) | yes | yes (2012+ for PERCENT_RANK, CUME_DIST) |
| Round a `PERCENT_RANK` | `ROUND(CAST(x AS NUMERIC), 2)` (double has no 2-arg `ROUND`) | `ROUND(x, 2)` | `ROUND(x, 2)` | `ROUND(CAST(x AS DECIMAL(10,4)), 2)` (sqlcmd prints a float 0.4 as 0.40000000000000002) |
| Reserved word trap | | `cume_dist`, `rank`, `rows` are reserved: pick other aliases | | |
| Filter on a rank | wrap in a subquery or CTE (`WHERE` runs before window functions) | same | same | same |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/ranking DB=postgresql      # or mysql, oracle, sqlserver
make check LESSON=sql/ranking                  # compare all four with expected.json
```

## Common mistakes

- `ROW_NUMBER()` without a tie-breaker in `ORDER BY`: the "first" row per group changes
  between runs and between databases.
- `WHERE rnk <= 3` in the same query that computes `rnk`: window functions run after `WHERE`,
  so filter in an outer query or a CTE (see [`../windowpatterns`](../windowpatterns)).
- Using `RANK()` for "the Nth highest value": with ties there may be no row with rank N; use
  `DENSE_RANK()`.
- Expecting `NTILE` buckets to split on value: tied rows can land in different buckets.
