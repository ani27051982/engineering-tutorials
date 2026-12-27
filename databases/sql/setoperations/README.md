# Set operations: UNION, UNION ALL, INTERSECT, EXCEPT / MINUS

Author: Animesh Kumar Dubey

A set operation combines the results of two queries **vertically**: the rows of one result
are stacked on, matched against or removed from the rows of the other. (A join combines tables
horizontally, column by column.) `UNION` returns rows that are in either result, `INTERSECT`
rows that are in both, and `EXCEPT` (Oracle: `MINUS`) rows of the first that are not in the
second. Without `ALL` the results are treated as **sets** and duplicates are removed; with
`ALL` they are **multisets** and every copy counts. The lesson compares the cities our
customers are in with the locations of our offices, where London appears four times.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../seed`](../seed) (`customers.city`, `departments.location`) and two tiny tables with NULLs |
| Checked results | [`expected.json`](expected.json); Oracle's different operator precedence is recorded in [`expected.oracle.json`](expected.oracle.json) |

## How it works

Office locations (8 rows: London x4, Bengaluru x2, Mumbai, Pune) against customer cities
(10 rows, all different, including London, Bengaluru, Mumbai and Pune once each):

| Operation | Result | Rule |
|---|---|---|
| `UNION` | 10 distinct cities | in either, duplicates removed (also duplicates within one side) |
| `UNION ALL` | 18 rows | everything, no duplicate check (cheapest) |
| `INTERSECT` | Bengaluru, London, Mumbai, Pune | in both |
| `EXCEPT` (customers first) | Berlin, Hamburg, Kolkata, Leeds, Manchester, Oslo | in the first, not in the second |
| offices `INTERSECT ALL` customers | Bengaluru, London, Mumbai, Pune | min(left count, right count) copies |
| offices `EXCEPT ALL` customers | Bengaluru, London, London, London | left count minus right count copies |

Rules that apply in every database:

- Both queries return the **same number of columns**, and each pair of columns has
  compatible types. The column **names** come from the first query.
- There is **one `ORDER BY`**, at the end, and it sorts the whole result. It may name result
  columns or positions; for an expression (such as a `CASE` that puts NULLs last), wrap the
  compound query in a subquery and sort that.
- **NULLs are equal** to each other here. `INTERSECT` matches a NULL on both sides and `UNION`
  keeps a single NULL, while a join on `a.code = b.code` never matches NULLs (the lesson shows
  both). Set operations use "is not distinct from" semantics, like `GROUP BY` and `DISTINCT`.
- **Precedence**: standard SQL gives `INTERSECT` higher precedence than `UNION` and `EXCEPT`.
  Oracle does not: all its set operators have equal precedence and run left to right. The
  query "UK cities UNION Indian cities INTERSECT offices" returns 6 rows in PostgreSQL, MySQL
  and SQL Server and 4 rows in Oracle. Always use parentheses when you mix operators.

## Syntax side by side

| | PostgreSQL 17 | MySQL 8.4 | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| `UNION` / `UNION ALL` | yes | yes | yes | yes |
| `INTERSECT` | yes | yes (8.0.31+) | yes | yes |
| Difference | `EXCEPT` | `EXCEPT` (8.0.31+) | `MINUS`; `EXCEPT` also since 21c | `EXCEPT` |
| `INTERSECT ALL` / `EXCEPT ALL` | yes | yes (8.0.31+) | yes (21c+; also `MINUS ALL`) | **no**: number the copies with `ROW_NUMBER() OVER (PARTITION BY value ORDER BY value)` and use plain `INTERSECT` / `EXCEPT` on (value, copy number) |
| `INTERSECT` binds tighter than `UNION` | yes | yes | **no**, left to right | yes |
| Mismatched column types | error | **converts silently** (numbers become text and sort as text) | error ORA-01790 | error (conversion failed) |
| Cast to text | `CAST(x AS VARCHAR(20))` | `CAST(x AS CHAR(20))` | `CAST(x AS VARCHAR2(20))` | `CAST(x AS VARCHAR(20))` |
| `ORDER BY` an expression | only via a subquery | allowed, but use a subquery to stay portable | only via a subquery | only via a subquery |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/setoperations DB=postgresql      # or mysql, oracle, sqlserver
make check LESSON=sql/setoperations                  # compare all four with expected*.json
```

## When to use it

- `UNION ALL` to stack similar data from several tables or queries (this year's and last year's
  orders, a report with a totals row). Use it by default: plain `UNION` must sort or hash the
  whole result to find duplicates.
- `UNION` when duplicates are possible and unwanted.
- `INTERSECT` and `EXCEPT` to compare two whole result sets, for example to test that a
  rewritten query returns the same rows as the old one, or to find keys present in one system and
  not in another. For the test, use `old EXCEPT ALL new` and `new EXCEPT ALL old`, both empty.
  Plain `EXCEPT` ignores duplicates, so a rewrite that returns a row twice would pass. SQL
  Server has no `EXCEPT ALL`: number the copies with `ROW_NUMBER` first, as in the table above.
- For "rows of A with no match in B" where you need more columns than the compared ones,
  `NOT EXISTS` is the better tool; `EXCEPT` compares every selected column.

## Common mistakes

- Writing `UNION` when `UNION ALL` was meant: rows that happen to be identical disappear, and
  the query is slower.
- Expecting `UNION` to keep duplicates that exist inside one side: it removes those too.
- An `ORDER BY` inside the first branch: a syntax error. Sort the whole result at the end.
- Mixing `UNION` and `INTERSECT` without parentheses: Oracle and the other three disagree.
- Relying on MySQL's silent type conversion: `1, 2, 10` comes back sorted as `1, 10, 2`.
- Using `NOT IN (subquery)` instead of `EXCEPT` when the subquery can return NULL: `NOT IN`
  then returns no rows at all, while `EXCEPT` treats NULLs as equal values.
