# Hierarchical queries: CONNECT BY and recursive WITH

Author: Animesh Kumar Dubey

A tree stored as "each row points at its parent" (an org chart, a category tree, a bill of
materials) needs a query that follows the pointers any number of levels deep. Oracle has
had its own syntax for this for decades: `START WITH` picks the root rows and
`CONNECT BY PRIOR` says how a parent links to its children. Pseudo-columns and functions
(`LEVEL`, `SYS_CONNECT_BY_PATH`, `CONNECT_BY_ROOT`, `CONNECT_BY_ISLEAF`,
`CONNECT_BY_ISCYCLE`) answer the usual tree questions directly. The standard recursive
`WITH` does the same job and runs on every database; this lesson writes the same queries
both ways.

| Script | [`oracle.sql`](oracle.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (employees.manager_id, departments.parent_dept_id, orders) |
| Checked results | [`expected.json`](expected.json) |

## How it works

```sql
SELECT LEVEL, first_name
FROM employees
START WITH manager_id IS NULL            -- the roots
CONNECT BY PRIOR emp_id = manager_id     -- PRIOR marks the parent row's column
ORDER SIBLINGS BY first_name;            -- sort children, keep the tree shape
```

- `LEVEL` is 1 for the roots, 2 for their children and so on. `LPAD(' ', 2 * (LEVEL - 1))`
  indents the output into a tree.
- `SYS_CONNECT_BY_PATH(col, '/')` builds the path from the root; `CONNECT_BY_ROOT col`
  returns a column of the root; `CONNECT_BY_ISLEAF` is 1 for rows without children.
- Moving `PRIOR` to the other side (`emp_id = PRIOR manager_id`) walks **up** from a leaf.
- `WHERE` is applied after the tree is built and removes single rows (their children stay);
  a condition inside `CONNECT BY` stops the walk and removes the whole branch.
- A loop in the data raises `ORA-01436`. `CONNECT BY NOCYCLE` returns the rows anyway and
  `CONNECT_BY_ISCYCLE = 1` marks the row whose child would close the loop.
- The recursive `WITH` version: the anchor member is the `START WITH`, the recursive member
  joins the table to the CTE. Oracle needs the column list after the CTE name.
  `SEARCH DEPTH FIRST BY col SET ord` gives the `ORDER SIBLINGS BY` order and
  `CYCLE col SET flag TO 'Y' DEFAULT 'N'` handles loops. Note the difference: the `CYCLE`
  clause flags the repeated row itself (it appears once more, flagged), `CONNECT_BY_ISCYCLE`
  flags its parent.
- `CONNECT BY LEVEL <= n` against `DUAL` is a quick row generator (a calendar of months).
  `LEVEL` cannot be used in a subquery of the same block (`ORA-01788`), so generate in a
  CTE and join.

## Syntax side by side

| | Oracle | PostgreSQL | MySQL 8.4 | SQL Server |
|---|---|---|---|---|
| Proprietary tree syntax | `START WITH ... CONNECT BY PRIOR` | none | none | none (`hierarchyid` type instead) |
| Recursive CTE | `WITH t (cols) AS (...)` | `WITH RECURSIVE t AS (...)` | `WITH RECURSIVE t AS (...)` | `WITH t AS (...)` (no `RECURSIVE` keyword) |
| Depth-first order | `ORDER SIBLINGS BY` or `SEARCH DEPTH FIRST BY` | `SEARCH DEPTH FIRST BY` (14+) or a path array | sort by a built path string | sort by a built path string |
| Cycle handling | `NOCYCLE` or `CYCLE ... SET` | `CYCLE ... SET` (14+) | track visited ids in a string | track visited ids; `MAXRECURSION` (default 100) stops runaways |
| Row generator | `CONNECT BY LEVEL <= n` | `generate_series` | recursive CTE | `GENERATE_SERIES` (2022) |

The portable recursive CTE versions live in the shared core lesson [`../../sql/ctes`](../../sql/ctes).

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=oracle/connectby DB=oracle
make check LESSON=oracle/connectby
```

## When to use it

- `CONNECT BY` for Oracle-only code: shorter, and `CONNECT_BY_ISLEAF` / `CONNECT_BY_ROOT`
  have no one-word equivalent in recursive `WITH`.
- Recursive `WITH` for code that may move to another database, and for recursions that
  are not plain parent/child walks (running totals over a path, graph searches with a
  computed cost).

## Common mistakes

- Putting `PRIOR` on the wrong side and walking up instead of down (or the other way round).
- Using `ORDER BY` instead of `ORDER SIBLINGS BY`: the result is sorted but no longer a tree.
- Filtering in `WHERE` when you meant to cut a branch (or the reverse).
- Forgetting `NOCYCLE` / `CYCLE` on data that can contain loops (user-entered hierarchies,
  graphs).
- Assuming one root: `START WITH parent_dept_id IS NULL` returns two trees here, Head
  Office and Legal. `CONNECT_BY_ROOT` tells you which tree each row belongs to.
