# Bulk processing: BULK COLLECT, LIMIT, FORALL, SAVE EXCEPTIONS

Author: Animesh Kumar Dubey

PL/SQL code runs in the PL/SQL engine and SQL statements run in the SQL engine. A loop that
sends one `INSERT` per row switches between the two engines once per row (a **context
switch**), and with a million rows those switches are most of the run time. `BULK COLLECT`
fetches many rows into a collection in one switch; `FORALL` sends one DML statement with a
whole collection of bind values in one switch. Same work, a fraction of the overhead,
usually 5 to 20 times faster.

| Script | [`oracle.sql`](oracle.sql) |
|---|---|
| Uses | 20 000 generated readings plus the shared sample data in [`../../sql/seed`](../../sql/seed) |
| Checked results | [`expected.json`](expected.json) (the timings are printed only) |

## How it works

- **Row by row versus bulk.** Section 1 copies 20 000 rows both ways and prints the time
  of each (`DBMS_UTILITY.GET_TIME`, hundredths of a second). Fastest of all is still plain
  `INSERT INTO ... SELECT`: use PL/SQL only when each row needs logic SQL cannot express.
- **`BULK COLLECT INTO`** fills one collection per column, or a collection of records.
  It never raises `NO_DATA_FOUND`; test `.COUNT`.
- **`LIMIT`** keeps memory (PGA) bounded: `FETCH c BULK COLLECT INTO l LIMIT 1000` in a
  loop. The classic bug is `EXIT WHEN c%NOTFOUND` right after the fetch: the last batch is
  usually partial, `%NOTFOUND` is already true, and those rows are skipped. The lesson's
  wrong loop loses 2 000 of 20 000 rows. Exit on `l.COUNT = 0` (or test `%NOTFOUND` at the
  end of the loop body).
- **`FORALL i IN 1 .. l.COUNT <one DML statement>`** is not a loop: it is one statement
  executed with many sets of binds. `SQL%BULK_ROWCOUNT(i)` gives the rows affected by the
  i-th set; `RETURNING ... BULK COLLECT INTO` gets values back without another query.
- **`SAVE EXCEPTIONS`**: every element is tried; afterwards Oracle raises `ORA-24381` once.
  `SQL%BULK_EXCEPTIONS(j).ERROR_INDEX` is the failing element, `.ERROR_CODE` the positive
  `ORA-` number. Without it the first failure stops the `FORALL`. The rows before it stay
  done inside the transaction if the block handles the exception; if nobody handles it, the
  whole call is rolled back.
- **Sparse collections**: `FORALL i IN 1 .. COUNT` fails on deleted elements; use
  `INDICES OF` (skip the holes) or `VALUES OF` (an index collection).
- The lesson logs through an `AUTONOMOUS_TRANSACTION` procedure, so log rows survive the
  `ROLLBACK` a demo block does at its end.

## Syntax side by side

| | Oracle PL/SQL | PostgreSQL | MySQL | SQL Server |
|---|---|---|---|---|
| Fetch many rows in one call | `BULK COLLECT INTO ... LIMIT n` | `FETCH n FROM cursor`, or arrays with `array_agg` | none in stored programs | none; work set-based |
| Bind a collection to one DML | `FORALL` | `INSERT ... SELECT unnest($1::int[], $2::text[])` | multi-row `VALUES` | table-valued parameters, `INSERT ... SELECT` |
| Continue past failing rows | `SAVE EXCEPTIONS` | no (savepoint per row) | `INSERT IGNORE` | no (TRY...CATCH per row) |
| From the application | JDBC `addBatch` / array DML in drivers | `COPY`, `executemany` with pipelining | batched inserts (drivers can rewrite them into multi-row `VALUES`) | `SqlBulkCopy`, TVPs |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=oracle/bulkcollect DB=oracle     # shows the timings too
make check LESSON=oracle/bulkcollect
```

## When to use it

- PL/SQL that must process rows one by one (calls a procedure per row, complex branching)
  over thousands of rows: fetch in batches with `LIMIT` (100 to 1000) and write with
  `FORALL`.
- Loads where a few bad rows should be reported, not stop the load: `SAVE EXCEPTIONS`, or
  DML error logging (see [`../merge`](../merge)).
- Not when one SQL statement can do the whole job.

## Common mistakes

- `EXIT WHEN c%NOTFOUND` straight after a `FETCH ... LIMIT`: the last partial batch is lost.
- `BULK COLLECT` of a huge table without `LIMIT`: the whole result sits in session memory.
- Putting more than one statement, or an `IF`, inside `FORALL` (it takes exactly one DML).
- Using collection methods (`.COUNT`) or `SQL%` attributes directly inside a SQL statement:
  copy them into a variable first (the lesson hit `ORA-00984` and `ORA-00911` this way).
- Catching `ORA-24381` with `WHEN OTHERS` and not reading `SQL%BULK_EXCEPTIONS`: the
  failed rows are silently lost.
