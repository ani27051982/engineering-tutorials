# T-SQL: variables, control flow, TRY...CATCH, table types, dynamic SQL

Author: Animesh Kumar Dubey

T-SQL is SQL Server's dialect of SQL with procedural extensions. Unlike PL/SQL or
PL/pgSQL there is no separate language and no block structure to learn: any script can
declare variables, branch and loop. What you do have to learn is the **batch**: a script is
cut into batches by `GO` (a command of the client tools, not of T-SQL), and a variable
lives only until the end of its batch. This lesson covers the building blocks you need to
write a safe stored procedure: variables, `IF` / `WHILE`, error handling with
`TRY...CATCH` and `THROW`, transactions that roll back cleanly, table-valued parameters,
and dynamic SQL without SQL injection.

| Script | [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (employees, departments, customers) |
| Checked results | [`expected.json`](expected.json) (blocks write what they computed into `lesson_log`) |

## How it works

- **Variables.** `DECLARE @x INT = 5;` `SET` assigns one value; `SELECT @a = col1, @b = col2
  FROM ...` assigns several. Traps of `SELECT` assignment: with several rows the variable
  silently keeps the **last** row's value; with no rows it keeps its **old** value.
  `SET @x = (SELECT ...)` fails on several rows and gives `NULL` for none.
- **Control flow.** `IF ... ELSE`, `WHILE` with `BREAK` and `CONTINUE`. Without
  `BEGIN ... END` they control only the next statement. There is no `FOR` loop.
- **`TRY...CATCH`.** An error in `BEGIN TRY` jumps to `BEGIN CATCH`, where `ERROR_NUMBER()`,
  `ERROR_MESSAGE()`, `ERROR_SEVERITY()`, `ERROR_LINE()` describe it. `THROW 50001, 'msg', 1`
  raises your own error; `THROW;` alone re-throws the caught one. The statement before
  `THROW` must end with `;`.
- **Transactions.** Most run-time errors undo only the failing statement and let the batch
  continue. The robust procedure pattern is `SET XACT_ABORT ON` + `BEGIN TRANSACTION` in
  `TRY`, and in `CATCH`: `IF XACT_STATE() <> 0 ROLLBACK; THROW;`. The lesson's transfer
  procedure leaves both accounts untouched when the second update breaks a `CHECK`. An
  `UPDATE` that finds no row is not an error, so the procedure also tests `@@ROWCOUNT` after
  each update: without that, a transfer to an account that does not exist would take the money
  and deliver it nowhere. It refuses amounts that are not positive for the same reason.
- **What `CATCH` cannot catch.** A missing table at the same level (a compile error of the
  statement, from deferred name resolution) ends the batch without entering `CATCH`. The
  same error one level down (dynamic SQL, a called procedure) is caught.
- **Table types.** `CREATE TYPE dbo.id_list AS TABLE (...)` lets a client send many rows to a
  procedure in one call as a `READONLY` table-valued parameter.
- **`SET NOCOUNT ON`** at the top of procedures stops the "n rows affected" message after
  every statement: less network chatter, and some drivers mistake those messages for
  result sets.
- **Dynamic SQL.** `sp_executesql @sql, N'@name NVARCHAR(100)', @name = @value` passes values
  as typed parameters: no injection, and one cached plan for every value. Concatenating
  `' OR 1 = 1 --` into the text matches every customer; as a parameter it matches none.
  Identifiers cannot be parameters: validate them against the catalog and wrap them in
  `QUOTENAME`.

## Syntax side by side

| | SQL Server T-SQL | PostgreSQL PL/pgSQL | MySQL | Oracle PL/SQL |
|---|---|---|---|---|
| Variable | `DECLARE @x INT = 1;` | `DECLARE x int := 1;` inside a block | `SET @x = 1;` (session) or `DECLARE` in routines | `x NUMBER := 1;` in `DECLARE` |
| Raise an error | `THROW 50001, 'msg', 1;` | `RAISE EXCEPTION 'msg';` | `SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'msg';` | `RAISE_APPLICATION_ERROR(-20001, 'msg');` |
| Handle errors | `BEGIN TRY ... BEGIN CATCH` | `EXCEPTION WHEN ... THEN` | `DECLARE ... HANDLER FOR` | `EXCEPTION WHEN ... THEN` |
| Error in a transaction | statement rolled back, transaction stays open (unless `XACT_ABORT ON`) | transaction aborted until `ROLLBACK` | statement rolled back | statement rolled back |
| Pass a set of rows | table-valued parameter | array parameter | JSON or a temporary table | collection type |
| Dynamic SQL with binds | `sp_executesql` | `EXECUTE ... USING` | `PREPARE ... EXECUTE ... USING` | `EXECUTE IMMEDIATE ... USING` |

The portable procedures lesson is [`../../sql/procedures`](../../sql/procedures).

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sqlserver/tsql DB=sqlserver
make check LESSON=sqlserver/tsql
```

By hand: `sqlcmd -I -C -S localhost -U sa -d <db> -i ../../sql/seed/sqlserver.sql,sqlserver.sql`.

## When to use it

- Stored procedures that are the only door to the data (permissions on procedures, not
  tables), with the `XACT_ABORT` + `TRY...CATCH` + `THROW` skeleton.
- Table-valued parameters whenever a client would otherwise call a procedure once per row
  or pass a comma separated string.
- `sp_executesql` for genuinely dynamic queries (optional filters, a chosen sort column).

## Common mistakes

- `SELECT @x = col FROM t WHERE ...` returning several rows or none, and trusting `@x`.
- A `CATCH` block that swallows the error (no `THROW`), so the caller thinks it worked.
- `BEGIN TRANSACTION` without `XACT_ABORT ON`: after an error the transaction can stay open
  on a pooled connection and hold locks.
- Taking "no error" for "done": an `UPDATE` of 0 rows succeeds. Test `@@ROWCOUNT`.
- Building SQL with `+ @input +` and `EXEC (@sql)`: SQL injection and a new plan per value.
- Forgetting that a variable dies at `GO`, or that `GO` is not T-SQL (it fails inside
  dynamic SQL and in most drivers).
- Missing `;` before `THROW` or before a `WITH` common table expression.
