# PL/SQL: blocks, variables, control flow, cursors, exceptions, packages

Author: Animesh Kumar Dubey

PL/SQL is Oracle's procedural language. It wraps SQL in blocks with variables, `IF`,
loops, cursors and exception handlers, and it runs inside the database, next to the data,
so a loop over rows costs no network round trips. Named blocks become procedures,
functions, triggers and, most importantly, **packages**: a public specification and a
private body that group related code and keep session state. This lesson walks through a
block from the first `DECLARE` to a package called from plain SQL.

| Script | [`oracle.sql`](oracle.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (employees, departments) |
| Checked results | [`expected.json`](expected.json) (each block writes what it computed into `lesson_log`) |

## How it works

- **Block structure.** `DECLARE` (optional) declares variables, `BEGIN` holds the code,
  `EXCEPTION` (optional) holds the handlers, `END;` closes it. In SQL*Plus, SQLcl and this
  repo's runner a block ends with a line containing only `/`.
- **Anchored types.** `v_salary employees.salary%TYPE` takes the type of a column;
  `r employees%ROWTYPE` declares a record with one field per column. Code keeps compiling
  when a column grows from `NUMBER(10,2)` to `NUMBER(12,2)`.
- **`SELECT ... INTO`** must return exactly one row: none raises `NO_DATA_FOUND`, two or
  more raise `TOO_MANY_ROWS`.
- **Control flow.** `IF ... ELSIF ... ELSE ... END IF` (note `ELSIF`), the `CASE`
  statement (raises `CASE_NOT_FOUND` when nothing matches and there is no `ELSE`), the
  basic `LOOP` with `EXIT WHEN`, `WHILE`, and the numeric `FOR i IN 1 .. n` (also
  `REVERSE`), plus `CONTINUE`.
- **Cursors.** An explicit cursor is `OPEN`, `FETCH`, `EXIT WHEN c%NOTFOUND`, `CLOSE`. The
  cursor `FOR` loop does all four for you and, with the default optimizer level, fetches
  100 rows at a time behind the scenes. `SQL%ROWCOUNT` tells how many rows the last DML
  touched.
- **Exceptions.** Handle predefined ones by name, declare your own with `EXCEPTION` and
  `RAISE`, give a name to any `ORA-` number with `PRAGMA EXCEPTION_INIT`, and send your own
  error code (-20000 to -20999) to the caller with `RAISE_APPLICATION_ERROR`. An exception
  nobody handles rolls back the work of the failed call (the anonymous block) and reaches
  the client.
- **Packages.** The spec lists what callers may use; the body implements it and may hold
  private functions and package variables. Package variables live for the whole session.
  A function without side effects can be called from SQL (`SELECT payroll.annual_bonus(emp_id) ...`).
- **`DBMS_OUTPUT`.** `PUT_LINE` writes to a buffer in the session. Nothing is printed until
  the client reads the buffer after the call (`SET SERVEROUTPUT ON` in SQL*Plus). The last
  block reads the buffer back with `GET_LINE` to show the mechanism.

## Syntax side by side

| | Oracle PL/SQL | PostgreSQL PL/pgSQL | MySQL stored programs | SQL Server T-SQL |
|---|---|---|---|---|
| Anonymous block | `DECLARE ... BEGIN ... END;` + `/` | `DO $$ DECLARE ... BEGIN ... END $$;` | none (only inside routines) | any batch; variables live until `GO` |
| Column-anchored type | `%TYPE`, `%ROWTYPE` | `%TYPE`, `%ROWTYPE` | no | no |
| Raise own error | `RAISE_APPLICATION_ERROR(-20001, msg)` | `RAISE EXCEPTION 'msg'` | `SIGNAL SQLSTATE '45000'` | `THROW 50001, msg, 1` |
| Catch errors | `EXCEPTION WHEN ... THEN` | `EXCEPTION WHEN ... THEN` | `DECLARE ... HANDLER` | `BEGIN TRY ... BEGIN CATCH` |
| Group code with state | packages | schemas (no package state) | no | schemas (no package state) |
| Print debug output | `DBMS_OUTPUT.PUT_LINE` | `RAISE NOTICE` | `SELECT` | `PRINT` |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=oracle/plsql DB=oracle      # print every check
make check LESSON=oracle/plsql              # compare with expected.json
```

By hand in SQL*Plus or SQLcl: load `../../sql/seed/oracle.sql`, `SET SERVEROUTPUT ON`, then
`@oracle.sql`.

## When to use it

- Logic that touches many rows and must stay close to the data (batch jobs, data fixes,
  validation that spans tables).
- An API of packages in front of the tables, so applications call `orders_api.place(...)`
  instead of writing to tables directly.
- Not for work one SQL statement can do: a single `UPDATE ... WHERE` beats a cursor loop
  every time (see [`../bulkcollect`](../bulkcollect)).

## Common mistakes

- `SELECT ... INTO` without handling `NO_DATA_FOUND`: fine when the row must exist, a crash
  when it may not.
- `WHEN OTHERS THEN NULL;`: hides every error, including the ones you never expected. Log
  and `RAISE;` again. Cut the text to the log column's length first: a handler that fails
  itself (`ORA-12899` on a long `SQLERRM`) logs nothing.
- Testing `%NOTFOUND` before the first `FETCH`, or using the record after a failed fetch
  (it still holds the previous row).
- Forgetting `CLOSE` on explicit cursors in long-running sessions (`ORA-01000: maximum open
  cursors exceeded`).
- Expecting `DBMS_OUTPUT` lines while a long block runs: they arrive only when the call ends,
  and only if the client asks for them.
- Relying on package state in a connection pool: the next request may get another session,
  and recompiling the package resets the state (`ORA-04068`).
