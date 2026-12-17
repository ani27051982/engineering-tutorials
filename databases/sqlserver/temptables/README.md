# #temp tables, ##global temp tables, table variables and CTEs

Author: Animesh Kumar Dubey

SQL Server offers four ways to hold an intermediate result: a local temporary table
(`#name`), a global temporary table (`##name`), a table variable (`@name`) and a common
table expression (`WITH name AS (...)`). They look interchangeable and are not. They differ
in **scope** (who can see them and for how long), **statistics** (whether the optimizer
knows what is in them), **recompiles**, and **transactions**. All but the CTE live in
**tempdb**, the scratch database every session on the instance shares.

| Script | [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (employees, customers) and a second session |
| Checked results | [`expected.json`](expected.json) |

## How it works

| | `#temp` | `##global` | `@table variable` | CTE |
|---|---|---|---|---|
| Visible to | the session (and procedures it calls) | every session | the batch or procedure | one statement |
| Dropped | at session end, or when the creating procedure returns | when its creator's session ends and nobody uses it | at the end of the batch | after the statement |
| Stored | tempdb | tempdb | tempdb | nowhere (expanded into the query) |
| Column statistics | yes, auto-created | yes | no | uses the base tables' |
| Row count known to the optimizer | yes | yes | 1 row guessed before 2019; actual count at first compile with compatibility 150+ | n/a |
| Causes recompiles | yes, when enough rows change | yes | no | n/a |
| Undone by `ROLLBACK` | yes | yes | **no** | n/a |
| Indexes | any | any | inline `PRIMARY KEY`, `UNIQUE`, `INDEX` only | n/a |

What the script shows:

- `#engineers` exists in tempdb under a padded name with a unique suffix; a second session
  cannot see it, but it can see `##shared_customers`.
- Inside one batch, `BEGIN TRANSACTION`, insert into a table variable and a `#temp` table,
  `ROLLBACK`: the table variable still has its row, the `#temp` table does not. Table
  variables are therefore the place to keep a log of a transaction you are about to roll back.
- After `GO` the table variable is gone and the `#temp` table remains.
- Filtering `#engineers` on `salary` makes SQL Server auto-create a column statistic on it
  (visible in `tempdb.sys.stats`).
- A `#temp` table created in a procedure is visible in the procedures it calls and is
  dropped when the creating procedure returns.
- A CTE referenced twice is evaluated twice: with `NEWID()` the two references disagree. A
  `#temp` table holds one computed result.
- `sys.dm_db_session_space_usage` shows a session's tempdb allocations.
- Temp table columns get **tempdb's** default collation; declare text columns `COLLATE
  DATABASE_DEFAULT` to avoid collation conflicts when joining to your own tables.

## Syntax side by side

| | SQL Server | PostgreSQL | MySQL 8.4 | Oracle |
|---|---|---|---|---|
| Session temp table | `CREATE TABLE #t` or `SELECT ... INTO #t` | `CREATE TEMP TABLE t` (optionally `ON COMMIT DROP`) | `CREATE TEMPORARY TABLE t` | private temporary table `ORA$PTT_t` (18c+) |
| Shared definition, private rows | no | no | no | global temporary table (`CREATE GLOBAL TEMPORARY TABLE`) |
| Visible to all sessions | `##t` | no | no | no |
| Variable holding rows | table variable `@t` | arrays, or a temp table | no | collections in PL/SQL |
| CTE materialised | never | `MATERIALIZED` / `NOT MATERIALIZED` hint (12+) | sometimes (optimizer choice) | `/*+ MATERIALIZE */` hint |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sqlserver/temptables DB=sqlserver
make check LESSON=sqlserver/temptables
```

## When to use it

- **CTE**: readability inside one statement; recursion.
- **Table variable**: small sets (tens of rows), table-valued parameters, and data that must
  survive a rollback.
- **`#temp` table**: anything bigger, anything you join or filter on (statistics), results
  reused by several statements, and breaking a monster query into steps.
- **`##global`**: rarely; ad-hoc debugging across sessions. In application code two
  callers collide on the name.

## Common mistakes

- Big table variables joined to big tables: no statistics, and before 2019 a 1-row guess
  that leads to nested loops over millions of rows.
- Assuming a CTE is computed once and cached.
- Expecting `ROLLBACK` to clear a table variable.
- Creating `##` tables in procedures that can run concurrently.
- Ignoring tempdb: spills, version store and many temp objects can fill it for every
  database on the instance.
- Collation conflicts between `#temp` text columns and user tables.
