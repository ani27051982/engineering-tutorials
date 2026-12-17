# Oracle Database: extra lessons

Author: Animesh Kumar Dubey

The shared SQL lessons in [`../sql`](../sql) run the same queries on PostgreSQL, MySQL,
Oracle and SQL Server. The lessons in this folder cover what only Oracle has, or what
Oracle does very differently. They run on Oracle Database 23ai Free (the container in
[`../docker-compose.yml`](../docker-compose.yml) reports itself as "Oracle AI Database 26ai
Free", release 23.26), and like the core lessons every one is checked against its own
`expected.json`.

## What makes Oracle different

- **PL/SQL and packages.** A full procedural language with anchored types (`%TYPE`,
  `%ROWTYPE`), exception handling and packages that keep session state. Many Oracle
  applications put their whole business layer in packages.
- **Readers never block writers.** Multiversion read consistency comes from undo
  segments, with nothing to switch on; a query sees the data as of its start, and
  `SELECT ... AS OF TIMESTAMP` (flashback query) can read the past.
- **Empty string is NULL.** `''` and `NULL` are the same thing in `VARCHAR2`, a frequent
  surprise when porting from the other three databases.
- **`DUAL` and `CONNECT BY`.** A one-row table for expressions (23ai finally allows
  `SELECT 1` without `FROM`) and the original hierarchical query syntax.
- **No `ON CONFLICT`: `MERGE` is the upsert**, with Oracle extensions (`DELETE WHERE`, a
  `WHERE` per branch) and DML error logging.
- **The richest partitioning**: interval, reference, automatic list, composite, exchange.
- **A transparent, hintable optimizer**: `DBMS_XPLAN`, `DBMS_STATS`, histograms, hints, SQL
  plan baselines.
- **A schema is a user.** `CREATE USER` creates the namespace; the lesson runner gives every
  lesson its own user.

## Extra lessons

| Lesson | What it teaches |
|---|---|
| [`plsql`](plsql) | anonymous blocks, `%TYPE` / `%ROWTYPE`, `IF` / `CASE` / loops, explicit cursors and cursor `FOR` loops, `NO_DATA_FOUND` / `TOO_MANY_ROWS` / user-defined exceptions / `RAISE_APPLICATION_ERROR`, packages with session state, how `DBMS_OUTPUT` really works |
| [`sequences`](sequences) | `NEXTVAL` / `CURRVAL`, `CACHE` and why sequences have gaps, `CYCLE`, `DEFAULT seq.NEXTVAL`, identity columns `GENERATED ALWAYS` / `BY DEFAULT` / `ON NULL`, `START WITH LIMIT VALUE` |
| [`connectby`](connectby) | `START WITH` / `CONNECT BY PRIOR`, `LEVEL`, `SYS_CONNECT_BY_PATH`, `CONNECT_BY_ROOT`, `CONNECT_BY_ISLEAF`, `ORDER SIBLINGS BY`, `NOCYCLE`, the same queries with recursive `WITH` (`SEARCH`, `CYCLE`) |
| [`merge`](merge) | upsert with `MERGE`, conditional update and insert branches, `DELETE WHERE`, `ORA-30926` and `ORA-38104`, `LOG ERRORS INTO` with `DBMS_ERRLOG` |
| [`bulkcollect`](bulkcollect) | context switches, `BULK COLLECT` with `LIMIT` (and the lost-last-batch bug), `FORALL`, `SQL%BULK_ROWCOUNT`, `SAVE EXCEPTIONS` with `SQL%BULK_EXCEPTIONS`, `INDICES OF` |
| [`partitioning`](partitioning) | interval partitioning (partitions created automatically), pruning in the plan, local indexes, reference partitioning, automatic list partitioning, partition exchange, dropping a partition |
| [`hints`](hints) | `EXPLAIN PLAN` and `DBMS_XPLAN`, `DBMS_STATS` and histograms, clustering factor, hints `FULL`, `INDEX`, `LEADING`, `USE_NL`, `USE_HASH`, `PARALLEL`, the hint report, estimated versus actual rows, why hints are a last resort |

## Shared core lessons

These run on all four databases, Oracle included, with the differences explained in each
README: [`querying`](../sql/querying), [`datatypes`](../sql/datatypes),
[`joins`](../sql/joins), [`subqueries`](../sql/subqueries), [`setoperations`](../sql/setoperations),
[`aggregates`](../sql/aggregates), [`ctes`](../sql/ctes), [`ranking`](../sql/ranking),
[`valuefunctions`](../sql/valuefunctions), [`partitionby`](../sql/partitionby),
[`windowpatterns`](../sql/windowpatterns), [`pivot`](../sql/pivot), [`json`](../sql/json),
[`views`](../sql/views), [`indexes`](../sql/indexes), [`partitioning`](../sql/partitioning),
[`procedures`](../sql/procedures), [`transactions`](../sql/transactions),
[`schemadesign`](../sql/schemadesign), [`security`](../sql/security),
[`operations`](../sql/operations).

## Run them

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=oracle/plsql DB=oracle     # print what one lesson's queries return
make check LESSON=oracle/plsql             # compare with expected.json
python3 tools/sqlrun.py check oracle/plsql oracle/sequences oracle/connectby oracle/merge \
    oracle/bulkcollect oracle/partitioning oracle/hints
```

Each lesson runs as a fresh Oracle user (schema) with the shared sample data loaded first.
By hand: connect with SQL*Plus or SQLcl to `localhost:1521/FREEPDB1`, run
`../sql/seed/oracle.sql`, then the lesson's `oracle.sql`.
