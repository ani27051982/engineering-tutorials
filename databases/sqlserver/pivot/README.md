# PIVOT, UNPIVOT and dynamic PIVOT

Author: Animesh Kumar Dubey

`PIVOT` turns the distinct values of one column into columns, with an aggregate filling
each cell (rows to columns). `UNPIVOT` does the reverse (columns to rows). SQL Server has
had both operators since 2005. Their catch is that the new columns must be named in the
query: when the list depends on the data (new categories, new years), the query has to be
built at run time, which is what **dynamic PIVOT** with `STRING_AGG`, `QUOTENAME` and
`sp_executesql` does.

| Script | [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (orders, order_items, products, customers) through the view `sales_lines` |
| Checked results | [`expected.json`](expected.json) |

## How it works

```sql
SELECT category, [Q1], [Q2], [Q3], [Q4]
FROM (SELECT category, qtr, revenue FROM sales_lines WHERE yr = 2024) AS src  -- only the needed columns
PIVOT (SUM(revenue) FOR qtr IN ([Q1], [Q2], [Q3], [Q4])) AS pvt
ORDER BY category;
```

- `FOR qtr IN ([Q1], ...)` lists the values that become columns, written as identifiers.
- Every source column that is neither aggregated nor pivoted becomes part of the **row
  grouping**. Pivot straight from a table with an extra `order_id` column and you get one
  row per category and order (24 rows instead of 3). Always pivot from a derived table or
  CTE with exactly the columns you need.
- Missing combinations are `NULL`; wrap pivoted columns in `ISNULL(col, 0)` in the outer
  select list.
- `PIVOT` takes exactly one aggregate. For several (revenue and order count) use
  conditional aggregation: `SUM(CASE WHEN category = 'Books' THEN revenue ELSE 0 END)`.
- `UNPIVOT (revenue FOR qtr IN ([Q1], [Q2], [Q3], [Q4]))` turns the quarter columns back
  into rows. All unpivoted columns must have the same type, and `NULL` cells are dropped
  silently. `CROSS APPLY (VALUES ...)` keeps them (see [`../apply`](../apply)).
- **Dynamic PIVOT.**
  `STRING_AGG(QUOTENAME(category), ', ') WITHIN GROUP (ORDER BY category)` builds
  `[Books], [Electronics], [Home]` from the data. Concatenate it into the statement and run
  it with `sp_executesql`, passing filter values as real parameters. `QUOTENAME` makes a
  hostile category name harmless. A new category becomes a new column the next time the
  query runs.

## Syntax side by side

| | SQL Server | Oracle | PostgreSQL | MySQL 8.4 |
|---|---|---|---|---|
| `PIVOT` operator | yes (2005+) | yes (11g+) | no | no |
| `UNPIVOT` operator | yes, drops `NULL`s | yes, `INCLUDE NULLS` option | no | no |
| Portable alternative | `SUM(CASE ...)` | `SUM(CASE ...)` | `SUM(...) FILTER (WHERE ...)`, `crosstab` (tablefunc) | `SUM(CASE ...)` or `SUM(cond * value)` |
| Unpivot alternative | `CROSS APPLY (VALUES ...)` | `UNION ALL` or `LATERAL` | `CROSS JOIN LATERAL (VALUES ...)` | `UNION ALL` or `JSON_TABLE` |
| Dynamic column list | `STRING_AGG` + `sp_executesql` | `LISTAGG` + `EXECUTE IMMEDIATE` (or `PIVOT XML`) | `string_agg` + `EXECUTE` in PL/pgSQL | `GROUP_CONCAT` + `PREPARE` |

The portable lesson on all four databases is [`../../sql/pivot`](../../sql/pivot).

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sqlserver/pivot DB=sqlserver
make check LESSON=sqlserver/pivot
```

## When to use it

- Report-shaped output where the column list is fixed (quarters, months, a known set of
  statuses): static `PIVOT`, or conditional aggregation for several measures.
- Spreadsheet-shaped input that must be normalised: `UNPIVOT`, or `VALUES` when `NULL`s
  matter.
- Dynamic `PIVOT` for ad-hoc reports. For application code, prefer returning rows and
  letting the client or reporting tool pivot: a result whose columns change is hard to
  consume.

## Common mistakes

- Pivoting a source with extra columns (silent extra grouping).
- Expecting `0` where there was no data (`NULL`).
- Trying two aggregates in one `PIVOT`.
- Building the dynamic column list without `QUOTENAME`, or concatenating filter values into
  the SQL instead of passing parameters.
- Treating `PIVOT` then `UNPIVOT` as a round trip: the aggregation cannot be undone.
