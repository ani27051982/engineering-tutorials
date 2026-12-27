# Pivot and unpivot: rows to columns and back

Author: Animesh Kumar Dubey

To **pivot** is to turn the distinct values of one column into columns of their own: one row
per date with a `north` and a `south` column, instead of one row per date and region. To
**unpivot** is the reverse: a wide table with `q1 .. q4` columns becomes one row per quarter.
Reports and spreadsheets want the wide shape; tables, joins and `GROUP BY` want the long one.
The portable way to pivot is a `CASE` expression inside an aggregate, which works in every
database. Oracle and SQL Server also have `PIVOT` and `UNPIVOT` operators, PostgreSQL has the
`FILTER` clause, and every database can unpivot with `UNION ALL`.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../seed`](../seed) (`daily_sales`, `orders`, `order_items`, `products`) and a small wide `quarterly_targets` table |
| Checked results | [`expected.json`](expected.json), identical on all four databases |

## How it works

**Pivot with CASE + GROUP BY.** Group by what should become the row (the date), and write one
conditional aggregate per output column:

```sql
SELECT sale_date,
       SUM(CASE WHEN region = 'North' THEN amount END) AS north,
       SUM(CASE WHEN region = 'South' THEN amount END) AS south
FROM daily_sales
GROUP BY sale_date;
```

A `CASE` without `ELSE` returns NULL for the other rows, and aggregates skip NULLs, so each
column only sees its own region. A cell with no rows at all is NULL with `SUM` and 0 with
`COUNT`; wrap `SUM` in `COALESCE(..., 0)` when the report wants zeros.

**The PIVOT operator** (Oracle, SQL Server) does the same with less typing:

```sql
SELECT * FROM (SELECT EXTRACT(YEAR FROM order_date) AS order_year, status FROM orders)
PIVOT (COUNT(*) FOR status IN ('delivered' AS delivered, 'shipped' AS shipped));
```

It groups by **every input column not named in the `PIVOT` clause**, so always feed it a
subquery with only the columns you need; one extra column (an `order_id`) silently turns the
result into one row per order.

**Unpivot.** `UNION ALL` of one `SELECT` per column works everywhere but reads the table
once per column. Better, one pass per row: `CROSS JOIN LATERAL (VALUES ('Q1', q1), ...)` in
PostgreSQL and MySQL, `CROSS APPLY (VALUES ('Q1', q1), ...)` in SQL Server, or the `UNPIVOT`
operator in Oracle and SQL Server. `UNPIVOT` **drops rows whose value is NULL** (Oracle by
default, unless you write `INCLUDE NULLS`; SQL Server always), the `VALUES` forms and
`UNION ALL` keep them. In the lesson South has no Q4 target, so the forms return 8 or 7 rows.

**Dynamic pivot.** SQL must know every output column when the statement is parsed, so a
`PIVOT ... IN (...)` list or a set of `CASE` columns has to be written out. To get one column
per value that exists *today*, you need two steps: query the distinct values and build the SQL
text from them (`STRING_AGG`, `GROUP_CONCAT`, `LISTAGG`), then run that text as dynamic SQL
(`EXECUTE` in PL/pgSQL, `PREPARE`/`EXECUTE` in MySQL, `EXECUTE IMMEDIATE` in PL/SQL,
`sp_executesql` in T-SQL). Every script does this as its last step. Because the values become
part of the SQL text, they must be quoted with the database's own functions (`format('%L',
...)` and `%I`, `QUOTE()` and backticks, `DBMS_ASSERT.ENQUOTE_LITERAL` / `ENQUOTE_NAME`,
`QUOTENAME`), or a value such as `x'); DROP TABLE orders; --` becomes code. The result has a
different shape every time the data changes, which is also why many teams pivot in the
reporting tool or application instead.

## Syntax side by side

| | PostgreSQL 17 | MySQL 8.4 | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| `CASE` + `GROUP BY` pivot | yes | yes | yes | yes |
| Shorter conditional aggregate | `COUNT(*) FILTER (WHERE status = 'x')` | `SUM(status = 'x')` (booleans are 1/0) | `COUNT(*) FILTER (WHERE status = 'x')` from 23.26.1 (26ai) | none |
| `PIVOT` operator | no (`crosstab()` in the `tablefunc` extension) | no | `PIVOT (agg FOR col IN ('v' AS alias, ...))` | `PIVOT (agg(col) FOR col IN ([v], ...)) p` |
| One-pass unpivot | `CROSS JOIN LATERAL (VALUES ('Q1', t.q1), ...) v(quarter, target)` | `CROSS JOIN LATERAL (VALUES ROW('Q1', t.q1), ...) AS v(quarter, target)` (8.0.19+) | `UNPIVOT [INCLUDE NULLS] (target FOR quarter IN (q1 AS 'Q1', ...))` | `CROSS APPLY (VALUES ('Q1', t.q1), ...) v(quarter, target)` |
| `UNPIVOT` operator | no | no | yes, NULLs excluded unless `INCLUDE NULLS` | yes, NULLs always excluded, same-type columns only |
| Build the column list | `STRING_AGG(x, ', ' ORDER BY x)` | `GROUP_CONCAT(x ORDER BY x SEPARATOR ', ')` | `LISTAGG(x, ', ') WITHIN GROUP (ORDER BY x)` | `STRING_AGG(x, ', ') WITHIN GROUP (ORDER BY x)` |
| Run it dynamically | `EXECUTE format(...)` in PL/pgSQL (a `DO` block or function) | `PREPARE s FROM @sql; EXECUTE s;` | `EXECUTE IMMEDIATE` in PL/SQL | `EXEC sp_executesql @sql` |
| Year / quarter of a date | `EXTRACT(YEAR / QUARTER FROM d)` | `EXTRACT(YEAR / QUARTER FROM d)` | `EXTRACT(YEAR FROM d)`, `TO_CHAR(d, 'Q')` | `YEAR(d)`, `DATEPART(quarter, d)` |

PostgreSQL's `crosstab(source_sql, category_sql)` from the `tablefunc` extension is not run in
the lesson: it needs `CREATE EXTENSION tablefunc` in the database, takes the source query as a
string, and still needs the output columns spelled out in a column definition list, so it is
no more dynamic than `FILTER`.

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/pivot DB=postgresql      # or mysql, oracle, sqlserver
make check LESSON=sql/pivot                  # compare all four with expected.json
```

## When to use it

- Pivot at the last step of a report query, for people to read. Keep tables long (one row
  per fact): a new region or status is then a new row, not an `ALTER TABLE`.
- Unpivot to repair a spreadsheet-shaped table (`jan`, `feb`, ... columns) into rows, so it can
  be grouped, joined and indexed.
- Prefer the `CASE` form when the query must run on more than one database or needs several
  different aggregates per cell; `PIVOT` is shorter for one aggregate in Oracle or SQL Server.
- Avoid dynamic pivots in application SQL: the column set changes with the data and breaks
  code that reads columns by name. Let the client pivot instead.

## Common mistakes

- `ELSE 0` inside `SUM(CASE ...)` when you need to tell "no data" from "zero", or forgetting
  `COALESCE` when the report needs zeros.
- Feeding `PIVOT` a table with extra columns: it groups by all of them.
- Losing rows silently with `UNPIVOT` because their value is NULL.
- Unpivoting columns of different types: `UNPIVOT` in SQL Server refuses, and `UNION ALL`
  converts them all to one type. Cast to a common type deliberately.
- Building a dynamic pivot by concatenating raw values into SQL text. Quote them with the
  database's own quoting functions.
- On MySQL 8.4.13 (the version this lesson was tested on), `CROSS JOIN LATERAL (VALUES ROW(...))`
  gave wrong rows when it was nested in a derived table that was then grouped; the MySQL
  script uses the older `CROSS JOIN` with a list of keys there. Test lateral queries on your
  own version.
