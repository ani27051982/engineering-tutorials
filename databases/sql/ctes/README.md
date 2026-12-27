# Common table expressions: WITH, several CTEs, recursive CTEs

Author: Animesh Kumar Dubey

A common table expression (CTE) is a named subquery written in front of a statement:
`WITH name AS (SELECT ...) SELECT ... FROM name`. It exists only for that one statement.
CTEs make a long query read top to bottom as a series of named steps, let one result be used
twice without writing it twice, and, in their **recursive** form, let a query refer to
itself: that is how SQL walks a hierarchy of unknown depth (an org chart, a category tree,
a bill of materials) or generates rows (every day of a month). All four databases support
CTEs; the recursive syntax differs in small but strict ways.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | `employees` (`manager_id`), `departments` (`parent_dept_id`), `daily_sales`, `orders`, `order_items`, `customers` from [`../seed`](../seed), plus a tiny `reports_to` table with a loop |
| Checked results | [`expected.json`](expected.json), identical on all four databases |

## How it works

**Plain CTEs.** `dept_avg` computes department averages once; the main query joins and
filters it. Several CTEs are separated by commas and each may use the ones before it
(`customer_revenue` → `average_revenue` → customers above average). A CTE may be referenced
more than once (`headcounts` is read three times to find the largest and smallest departments).

**Recursive CTEs** have two parts glued by `UNION ALL`:

```sql
WITH RECURSIVE org AS (
    SELECT emp_id, first_name, 1 AS lvl ...          -- anchor: where to start (the CEO)
    FROM employees WHERE manager_id IS NULL
    UNION ALL
    SELECT e.emp_id, e.first_name, o.lvl + 1 ...      -- recursive member: one level further
    FROM employees e JOIN org o ON e.manager_id = o.emp_id
)
SELECT ... FROM org;
```

The database runs the anchor, then runs the recursive member on the rows produced by the
previous round, again and again, until a round returns no rows. The lesson uses it to:

- draw the **org chart** from the CEO down, with each person's level and path
  (`Asha > Vikram > Meera > Priya > Fatima`), sorted as a tree by a zero-padded id path;
- walk **up** from Fatima to the CEO (4 steps);
- draw the **department tree** (two roots: Head Office and Legal) and count each
  department's employees **including its sub-departments** (Engineering = 10) by first
  pairing every department with all its descendants;
- **generate a calendar** of 14 days and left join it to North's sales, so the three days
  with no sales (4, 5 and 9 January) appear as 0 instead of being missing;
- **count to 200**, which shows the recursion limits of MySQL and SQL Server;
- **detect a cycle** (1 → 2 → 3 → 1) with the `CYCLE` clause in PostgreSQL and Oracle and
  with a hand-made path check in MySQL and SQL Server. All four return the same 4 rows,
  the last one flagged as closing the loop.

## Syntax side by side

| | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|
| Keyword | `WITH RECURSIVE` | `WITH RECURSIVE` (8.0+) | `WITH` | `WITH` |
| Column list after the name | optional | optional | **required** for a recursive CTE | optional |
| Column types | must match exactly: `CAST` both parts | taken from the anchor: `CAST` the anchor wide enough | taken from the anchor | must match exactly (error 240): `CAST` both parts |
| Depth limit | none | `cte_max_recursion_depth` (1000), error 3636 | none (stops with ORA-32044 on a cycle) | 100 by default, error 530; `OPTION (MAXRECURSION n)`, 0 = none |
| Cycle handling | `CYCLE col SET flag USING path` (14+) | path string by hand | `CYCLE col SET flag TO 'Y' DEFAULT 'N'` | path string by hand |
| Depth-first / breadth-first order | `SEARCH DEPTH FIRST BY ...` (14+) | sort key by hand | `SEARCH DEPTH FIRST BY ... SET` | sort key by hand |
| Number or date series without recursion | `generate_series` | none | `CONNECT BY LEVEL <= n` | `GENERATE_SERIES` (2022) |
| Older hierarchy syntax | | | `CONNECT BY PRIOR`, `LEVEL`, `SYS_CONNECT_BY_PATH` | |
| CTE in `INSERT`/`UPDATE`/`DELETE` | yes, and data-modifying CTEs | yes | yes (`INSERT ... WITH ... SELECT`) | yes (`WITH ... UPDATE cte`) |
| Statement before `WITH` | | | | must end with `;` |

## CTE, subquery or temporary table?

| | CTE | Derived table (subquery in FROM) | Temporary table |
|---|---|---|---|
| Lifetime | one statement | one statement | the session or transaction |
| Reuse | can be referenced several times in the statement | written out again for each use | any number of statements |
| Readability | named steps, top to bottom | nested inside out | separate statements |
| Recursion | yes | no | no (loop in procedural code instead) |
| Statistics and indexes | none of its own | none of its own | can be indexed and has statistics |
| Evaluated | referenced once: inlined like a subquery by default in PostgreSQL 12+, MySQL and SQL Server. Referenced twice: PostgreSQL and MySQL compute it once and reuse the rows, SQL Server runs it again for every reference. PostgreSQL `[NOT] MATERIALIZED` and Oracle `/*+ MATERIALIZE */` choose for yourself | inlined | stored once, read many times |
| Use it when | the query is complex but one statement, or you need recursion | a single small step | a large intermediate result is reused by several statements, or needs an index |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/ctes DB=postgresql      # or mysql, oracle, sqlserver
make check LESSON=sql/ctes                  # compare all four with expected.json
```

## When to use it

- Break a long query into named steps instead of nesting subqueries three levels deep.
- Walk any parent/child table (`manager_id`, `parent_id`) whose depth you do not know.
- Generate rows you do not have (calendar days, numbers) to fill gaps in reports.
- In SQL Server, remember that a CTE referenced twice is computed twice; if it is expensive,
  store it in a temporary table instead.

## Common mistakes

- No stopping condition in the recursive member, or data with a loop: PostgreSQL and Oracle
  run until they fail, MySQL and SQL Server stop at their limits with an error.
- `UNION` instead of `UNION ALL` in a recursive CTE: it removes duplicates on every round
  (slower), and SQL Server and Oracle (ORA-32040) do not allow it at all.
- A path column typed by the anchor (`first_name`, 50 characters) that the longer paths no
  longer fit: cast it wide in the anchor.
- Forgetting the column list in Oracle (ORA-32039), or the `;` before `WITH` in SQL Server.
- Sorting a tree by the readable path: names do not sort the way the tree is shaped, and
  collations differ. Build a sort key of zero-padded ids.
- Expecting a CTE to act as an optimisation fence or a cache. A CTE used once is usually inlined;
  check the plan before assuming it runs once.
- Filtering a recursive result by level in the outer query when the recursion itself could
  stop earlier (`WHERE o.lvl < 3` in the recursive member).
