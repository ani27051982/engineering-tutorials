# TOP, OFFSET ... FETCH and keyset paging

Author: Animesh Kumar Dubey

SQL Server has two ways to limit the rows of a query: its own `TOP (n)`, with extras
(`WITH TIES`, `PERCENT`, use in `UPDATE` and `DELETE`), and since 2012 the standard
`OFFSET ... FETCH`, made for paging. Both mean nothing without `ORDER BY`: "the first five
rows" of an unordered set are whatever rows the plan produces first. And both share a
scaling problem for deep pages, which **keyset paging** solves.

| Script | [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (employees with salary ties, 24 orders) |
| Checked results | [`expected.json`](expected.json) |

## How it works

- `TOP (5) ... ORDER BY salary DESC, emp_id`: always write the parentheses (required for
  variables, expressions and in DML).
- `TOP (5) WITH TIES ... ORDER BY salary DESC` adds the rows that tie with the fifth: 6 rows
  here, because Meera and Tom both earn 150 000. It needs `ORDER BY` and ties are judged on
  the `ORDER BY` columns only, so do not add a tie-breaker.
- `TOP (12) PERCENT` rounds up: 2.4 of 20 rows gives 3.
- `ORDER BY ... OFFSET 10 ROWS FETCH NEXT 5 ROWS ONLY` is page 3 of 5 rows. `ORDER BY` is
  mandatory (the statement does not parse without it). `COUNT(*) OVER ()` in the same query
  returns the total row count for a "page 3 of 5" label, because window functions run
  before `OFFSET`.
- A non-unique `ORDER BY` (by `status` only) makes pages nondeterministic: a row can appear
  on two pages and another on none. End every paging `ORDER BY` with a unique key.
- **Keyset paging.** Remember the last row of the page and ask for rows after it:
  `WHERE order_date >= @d AND (order_date > @d OR order_id > @id) ORDER BY order_date, order_id`
  with `TOP (5)`. With an index on the sort key every page is an index seek, so page 5 000
  costs the same as page 1, and rows inserted meanwhile do not shift the pages. Previous
  page: reverse the comparisons and the sort, then sort the result back. The sort columns must
  be `NOT NULL`, as here: after a page that ends on a `NULL` every comparison is unknown, so the
  next page is empty and the paging stops early.
- **Say where the seek starts.** The textbook condition `order_date > @d OR (order_date = @d AND
  order_id > @id)` returns the same rows, but with variables or parameters SQL Server reads the
  index from its first row and tests every row it passes. On 1 000 000 rows, for a page in the
  middle, that was 1 185 page reads against 3 with the `>= @d AND (...)` form. The script runs
  both on 100 000 rows. (With literals, or `OPTION (RECOMPILE)`, the textbook form seeks too.)
- **Chunked changes.** `DELETE TOP (10) FROM t WHERE ...` in a `WHILE @@ROWCOUNT > 0` loop
  keeps each transaction and the log small. `TOP` in DML takes no `ORDER BY`; to choose
  which rows, put `TOP ... ORDER BY` in a CTE and update or delete through it.

## Syntax side by side

| | SQL Server | PostgreSQL | MySQL 8.4 | Oracle |
|---|---|---|---|---|
| First n rows | `TOP (n)` or `OFFSET 0 ROWS FETCH NEXT n ROWS ONLY` | `LIMIT n` or `FETCH FIRST n ROWS ONLY` | `LIMIT n` | `FETCH FIRST n ROWS ONLY` (12c+) |
| Skip rows | `OFFSET m ROWS` (needs `ORDER BY`) | `OFFSET m` | `LIMIT m, n` or `LIMIT n OFFSET m` | `OFFSET m ROWS` |
| Include ties | `TOP (n) WITH TIES` | `FETCH FIRST n ROWS WITH TIES` (13+) | no | `FETCH FIRST n ROWS WITH TIES` |
| Percent | `TOP (n) PERCENT` | no | no | `FETCH FIRST n PERCENT ROWS ONLY` |
| Limit in `UPDATE` / `DELETE` | `TOP (n)` (no order) | no (use a subquery on the key) | `LIMIT n` with `ORDER BY` | no (use `ROWNUM` or a subquery) |
| Row-value comparison for keysets | no, write `a >= x AND (a > x OR b > y)` | `(a, b) > (x, y)` | `(a, b) > (x, y)` | no, write it out as in SQL Server |

The portable `LIMIT` / `FETCH FIRST` basics are in [`../../sql/querying`](../../sql/querying).

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sqlserver/offsetfetch DB=sqlserver
make check LESSON=sqlserver/offsetfetch
```

## When to use it

- `TOP (n)` for "the n best", `WITH TIES` when leaving out a tie would be unfair.
- `OFFSET ... FETCH` for small, admin-style result sets where users jump to page n.
- Keyset paging for infinite scroll, APIs and exports over big tables.
- `DELETE TOP (n)` loops for purging millions of rows without one giant transaction.

## Common mistakes

- `TOP` or `OFFSET` without `ORDER BY`, or with an `ORDER BY` that is not unique.
- Deep `OFFSET`s on big tables: the server still reads and discards every skipped row.
- Counting all rows again for every page, with a second query or with `COUNT(*) OVER ()`: both
  read the whole result. On 500 000 rows page 1 alone took 3 page reads, a separate `COUNT(*)`
  812 more, and `COUNT(*) OVER ()` 812 plus a 20 700-read work table. Count once and keep the
  number, or show only "next". Past the last page `COUNT(*) OVER ()` returns no row, so no total.
- Expecting `DELETE TOP (n) ... ORDER BY` to work: use a CTE.
- Keyset paging on a sort key without an index, which turns every page into a scan.
