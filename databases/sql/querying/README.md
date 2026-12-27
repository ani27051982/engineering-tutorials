# Querying: SELECT, WHERE, ORDER BY, DISTINCT, LIMIT, CASE, COALESCE

Author: Animesh Kumar Dubey

A single-table query reads in a fixed logical order: `FROM` picks the table, `WHERE` keeps
the rows whose condition is **true**, `SELECT` computes the output columns, `DISTINCT` removes
duplicate output rows, `ORDER BY` sorts them, and `LIMIT`/`TOP`/`FETCH FIRST` keeps the first
N. Almost all of this is standard SQL and reads the same in every database. The differences
that bite are small and specific: where `NULL` sorts, whether `LIKE` cares about case, how you
ask for the first N rows, and the names of the string and date functions.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | `employees`, `customers`, `products`, `orders` from [`../seed`](../seed), plus two small tables of its own |
| Checked results | [`expected.json`](expected.json); MySQL and SQL Server differ on purpose in two checks: [`expected.mysql.json`](expected.mysql.json), [`expected.sqlserver.json`](expected.sqlserver.json) |

## How it works

1. **`AND` before `OR`.** `dept_id = 6 OR dept_id = 7 AND salary > 100000` means
   `dept_id = 6 OR (dept_id = 7 AND salary > 100000)`: 8 rows instead of the 6 that the
   parenthesised version returns. Always bracket a mix of `AND` and `OR`.
2. **`IN`, `BETWEEN`, `LIKE`.** `BETWEEN` includes both ends. In `LIKE`, `%` is any run of
   characters and `_` exactly one; `ESCAPE '!'` makes `!_` and `!%` literal.
3. **Case sensitivity is a collation setting**, not a property of `LIKE`. PostgreSQL and Oracle
   compare case-sensitively by default; MySQL (`utf8mb4_0900_ai_ci`) and SQL Server
   (`SQL_Latin1_General_CP1_CI_AS`) do not. `LOWER(col) LIKE 'a%'` gives one answer everywhere.
4. **Three-valued logic.** Any comparison with `NULL` is UNKNOWN, and `WHERE` keeps only TRUE.
   So `= NULL` matches nothing (use `IS NULL`), and `dept_id <> 6` silently drops rows whose
   `dept_id` is `NULL` (14 rows, not 15).
5. **Where `NULL` sorts.** PostgreSQL and Oracle treat `NULL` as larger than every value
   (last when ascending); MySQL and SQL Server as smaller (first). `NULLS FIRST`/`NULLS LAST`
   exist only in PostgreSQL and Oracle; `ORDER BY CASE WHEN col IS NULL THEN 1 ELSE 0 END, col`
   works everywhere.
6. **`DISTINCT`** applies to the whole output row: 15 job titles, but 17 (department, job title) pairs.
7. **First N rows and pages.** Always with an `ORDER BY` that has a tie-breaker. `WITH TIES`
   keeps rows tied with the last one (6 people in the "top 5" salaries).
8. **`CASE`**: the simple form compares one value; the searched form checks conditions in order
   and returns the first match; no `ELSE` means `NULL`.
9. **`COALESCE(a, b, ...)`** returns the first non-NULL argument; **`NULLIF(a, b)`** returns
   `NULL` when `a = b`, which turns a division by zero into a `NULL` result.
10. **String and date functions**: concatenation, upper case, initials, the email domain,
    length, replace, trim; year and month, month start, date plus 30 days, days between dates,
    and `YYYY-MM` text.

## Syntax side by side

| | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|
| First 3 rows | `LIMIT 3` or `FETCH FIRST 3 ROWS ONLY` | `LIMIT 3` | `FETCH FIRST 3 ROWS ONLY` (12c+) | `SELECT TOP (3) ...` |
| Rows 4 to 6 | `OFFSET 3 ROWS FETCH NEXT 3 ROWS ONLY` or `LIMIT 3 OFFSET 3` | `LIMIT 3 OFFSET 3` (or `LIMIT 3, 3`) | `OFFSET 3 ROWS FETCH NEXT 3 ROWS ONLY` | `OFFSET 3 ROWS FETCH NEXT 3 ROWS ONLY` (needs `ORDER BY`) |
| Keep ties | `FETCH FIRST 5 ROWS WITH TIES` | none: `RANK() <= 5` in a subquery | `FETCH FIRST 5 ROWS WITH TIES` | `TOP (5) WITH TIES` |
| `NULL` in `ORDER BY ... ASC` | last | first | last | first |
| `NULLS FIRST / LAST` | yes | no | yes | no |
| `LIKE` with default settings | case-sensitive (`ILIKE` for insensitive) | case-insensitive | case-sensitive | case-insensitive |
| Concatenate | `a \|\| b` (NULL if either is NULL) | `CONCAT(a, b)` (`\|\|` is OR!) | `a \|\| b` (NULL counts as '') | `a + b` or `CONCAT(a, b)` |
| Substring / position | `SUBSTRING(s FROM n FOR len)`, `POSITION('@' IN s)` | `SUBSTRING(s, n, len)`, `LOCATE('@', s)`, `SUBSTRING_INDEX` | `SUBSTR(s, n, len)`, `INSTR(s, '@')` | `SUBSTRING(s, n, len)` (len required), `CHARINDEX('@', s)` |
| Left part | `LEFT(s, n)` | `LEFT(s, n)` | `SUBSTR(s, 1, n)` | `LEFT(s, n)` |
| Length | `LENGTH(s)` | `CHAR_LENGTH(s)` (`LENGTH` is bytes) | `LENGTH(s)` | `LEN(s)` (ignores trailing spaces) |
| Year of a date | `EXTRACT(YEAR FROM d)` | `YEAR(d)` or `EXTRACT` | `EXTRACT(YEAR FROM d)` | `YEAR(d)` or `DATEPART(year, d)` |
| Month start | `DATE_TRUNC('month', d)` (a timestamp) | `d - INTERVAL (DAY(d) - 1) DAY` | `TRUNC(d, 'MM')` | `DATETRUNC(month, d)` (2022+) |
| Add days | `d + 30` | `d + INTERVAL 30 DAY` | `d + 30` | `DATEADD(day, 30, d)` |
| Days between | `d2 - d1` | `DATEDIFF(d2, d1)` | `d2 - d1` | `DATEDIFF(day, d1, d2)` |
| Format as text | `TO_CHAR(d, 'YYYY-MM')` | `DATE_FORMAT(d, '%Y-%m')` | `TO_CHAR(d, 'YYYY-MM')` | `CONVERT(CHAR(7), d, 126)` or `FORMAT(d, 'yyyy-MM')` |
| Two-argument COALESCE | `COALESCE` | `IFNULL` or `COALESCE` | `NVL` or `COALESCE` | `ISNULL` or `COALESCE` |

`year_month` is a reserved word in MySQL (an `INTERVAL` unit), which is why the alias in the
date query is `yyyy_mm`.

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/querying DB=postgresql      # or mysql, oracle, sqlserver
make check LESSON=sql/querying                  # compare all four with the expected results
```

## When to use what

- Prefer `COALESCE` over `NVL`/`ISNULL`/`IFNULL`: it is standard, takes any number of
  arguments, and SQL Server's `ISNULL` silently takes the type (and length) of its first argument.
- Prefer `FETCH FIRST` where it exists (PostgreSQL, Oracle) because it is the standard and
  supports `WITH TIES`; in portable code that must also run on MySQL use `LIMIT` there and
  `TOP` in SQL Server.
- `OFFSET` paging is fine for the first pages of a screen; for deep paging or exports use
  keyset paging: remember the last row of the page and ask for the rows after it. For this
  lesson's `ORDER BY salary DESC, emp_id` that is `WHERE salary < :last_salary OR (salary =
  :last_salary AND emp_id > :last_id)`, which works in all four databases. The short form
  `(a, b) > (:a, :b)` needs PostgreSQL or MySQL and one sort direction for all columns.
  [`../../sqlserver/offsetfetch`](../../sqlserver/offsetfetch) runs both directions of it.
- Put a case-insensitive search on a case-insensitive collation or an expression index on
  `LOWER(col)` rather than wrapping the column in `LOWER()` in a query that must use an index.

## Common mistakes

- Mixing `AND` and `OR` without parentheses.
- `WHERE col = NULL` or `WHERE col <> 'x'` when the column has `NULL`s: the `NULL` rows vanish.
  Write `col IS NULL`, or `col <> 'x' OR col IS NULL`.
- `ORDER BY` with no tie-breaker before `LIMIT`/`OFFSET`: rows on the page boundary can repeat
  or disappear between pages.
- Expecting the same `NULL` position in `ORDER BY` on every database.
- `LIKE '%term%'` on a big table: a leading `%` cannot use a normal index.
- Using `_` or `%` in a `LIKE` pattern built from user input without escaping them.
- MySQL: `'a' || 'b'` is a logical OR (result 0), not concatenation.
- Oracle: `ROWNUM <= 3` together with `ORDER BY` in the same query block takes three arbitrary
  rows and then sorts them.
