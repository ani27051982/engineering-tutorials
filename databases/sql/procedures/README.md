# Stored procedures, functions, error handling and triggers

Author: Animesh Kumar Dubey

Every database can store code next to the data. A **function** returns a value (scalar) or a set
of rows (table function) and is used inside a query. A **procedure** is called on its own, takes
`IN` and `OUT` parameters and changes data. Both can raise their own errors and catch others. A
**trigger** is code the database runs by itself when rows change: before or after the change,
once per row or once per statement. The four procedural languages (PL/pgSQL, MySQL's SQL/PSM
dialect, PL/SQL, T-SQL) look different but solve the same problems, so this lesson builds one
small payroll example in all four and checks that they behave identically.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../seed`](../seed) (employees, orders, order_items) plus `salary_audit`, `statement_log`, `error_log` |
| Checked results | [`expected.json`](expected.json); MySQL's differences (no statement triggers, no table functions) in [`expected.mysql.json`](expected.mysql.json); the long error message of the other three in [`expected.postgresql.json`](expected.postgresql.json), [`expected.oracle.json`](expected.oracle.json) and [`expected.sqlserver.json`](expected.sqlserver.json) |

## How it works

| Object | What it does | Checked by |
|---|---|---|
| `fn_order_total(order_id)` | scalar function: order value | `order_totals`, `big_orders` |
| `dept_employees(dept_id)` | rows of one department (table function; a procedure in MySQL) | `dept_employees` |
| `give_raise(emp, pct, OUT new_salary)` | raises an error for a raise outside 0..20 % or an unknown employee | `call_with_out_parameter` and two `-- expect-error` calls |
| `safe_raise(emp, pct)` | calls `give_raise`, catches the error, writes at most 200 characters of it to `error_log` | `caught_errors`, `long_error_is_cut` (not MySQL) |
| audit trigger (AFTER, row) | writes old and new salary to `salary_audit` | `salary_audit` |
| statement trigger | writes one row per salary `UPDATE` to `statement_log` | `statement_log` |
| BEFORE trigger (SQL Server: `INSTEAD OF INSERT` and `AFTER UPDATE`) | lower-cases `email` on insert and update | `before_trigger`, `before_trigger_update` |

One `UPDATE ... WHERE dept_id = 7` changes four rows: four audit rows (row level) but one log row
(statement level). A job-title update changes no salary and writes nothing.

**BEFORE vs AFTER.** A BEFORE row trigger runs before the row is written and can change it
(`NEW.email := LOWER(...)`) or reject it; use it to normalize and validate. An AFTER trigger sees
the final row and is the place for side effects such as audit rows. **Row vs statement.** A row
trigger fires per row and sees `OLD`/`NEW`; a statement trigger fires once and, to see the rows,
needs transition tables (PostgreSQL), a compound trigger (Oracle) or the `inserted`/`deleted`
pseudo-tables (SQL Server, where every trigger is a statement trigger).

## Syntax side by side

| | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|
| Language | PL/pgSQL (`$$` body), or plain `LANGUAGE sql` | SQL/PSM (`DELIMITER //`) | PL/SQL (ends with `/`) | T-SQL (own batch, `GO`) |
| Scalar function | `CREATE FUNCTION f(p int) RETURNS numeric` | `... RETURNS DECIMAL(12,2) READS SQL DATA` (required with binlog on) | `... RETURN NUMBER IS ... BEGIN ... END;` | `CREATE FUNCTION dbo.f(@p INT) RETURNS DECIMAL(12,2)`; call as `dbo.f()` |
| Table function | `RETURNS TABLE (...)` or `RETURNS SETOF` | none: procedure returning a result set | `PIPELINED` + object/collection types (or `SQL_MACRO(TABLE)`) | inline TVF `RETURNS TABLE AS RETURN (SELECT ...)` |
| OUT parameter | `OUT p numeric`; `CALL p(1, 2, NULL)` returns a row | `OUT p ...`; `CALL p(1, 2, @x); SELECT @x` | `p OUT NUMBER`; call from a block with a variable | `@p ... OUTPUT`; `EXEC p @p = @x OUTPUT` (OUTPUT at the call too) |
| Raise an error | `RAISE EXCEPTION 'msg' USING ERRCODE = ...` | `SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'msg'` | `RAISE_APPLICATION_ERROR(-20001, 'msg')` | `THROW 50001, 'msg', 1;` (old: `RAISERROR`) |
| Catch it | `EXCEPTION WHEN OTHERS THEN ... SQLERRM` (block is a savepoint) | `DECLARE EXIT HANDLER FOR SQLEXCEPTION` + `GET DIAGNOSTICS` | `EXCEPTION WHEN OTHERS THEN ... SQLERRM` | `BEGIN TRY ... END TRY BEGIN CATCH ... ERROR_MESSAGE() END CATCH` |
| Rows changed | `FOUND`, `GET DIAGNOSTICS n = ROW_COUNT` | `ROW_COUNT()` | `SQL%ROWCOUNT` | `@@ROWCOUNT` |
| Trigger body | a function `RETURNS trigger`, then `CREATE TRIGGER ... EXECUTE FUNCTION` | inline | inline | inline |
| BEFORE row trigger | yes (`RETURN NEW`) | yes (`SET NEW.col = ...`) | yes (`:NEW.col := ...`) | no: `INSTEAD OF` or AFTER |
| Statement trigger | `FOR EACH STATEMENT` + `REFERENCING NEW TABLE` | **no** (row only) | without `FOR EACH ROW`; `COMPOUND TRIGGER` for both | always (`inserted` / `deleted`) |
| Column filter | `UPDATE OF salary`, `WHEN (...)` | none (use `IF` in the body) | `UPDATE OF salary`, `WHEN (...)` | `IF UPDATE(salary)` |
| Catalog | `information_schema.routines`, `.triggers` | same | `USER_OBJECTS`, `USER_TRIGGERS`, `USER_ERRORS` | `sys.objects`, `sys.triggers` |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/procedures DB=sqlserver      # or postgresql, mysql, oracle
make check LESSON=sql/procedures                 # compare all four with the expected files
```

## When to use it

- Functions for reusable calculations and parameterized row sources; prefer set-based SQL
  (a join) over a function called once per row on large tables.
- Procedures for multi-step operations that must apply the same rules for every caller
  (validate, change, log), and to cut network round trips.
- Triggers for things that must happen whatever wrote the row: audit trails, derived columns,
  normalization. Keep them small and side-effect free beyond the database; business workflows
  hidden in triggers are hard to find and to test.

## Common mistakes

- A SQL Server trigger that assumes one row (`SELECT @x = salary FROM inserted`): a multi-row
  `UPDATE` audits only one of them. Always join `inserted` to `deleted`.
- An Oracle row trigger that queries its own table: ORA-04091 "table is mutating". Use a compound
  trigger or move the logic.
- Forgetting `OUTPUT` at the T-SQL call site, or the statement before `THROW` without `;`.
- Swallowing errors in a handler (`WHEN OTHERS THEN NULL`): the caller thinks it worked. Log
  and re-raise (`RAISE;`, `RESIGNAL`, `THROW;`) unless you really handle it.
- A handler that fails itself: a message longer than the log column (or, in Oracle, a non-English
  one in a column sized in bytes) raises a new error, and the first one is lost. Cut the message.
- Assuming a caught error undoes earlier work: only PostgreSQL's `EXCEPTION` block rolls back
  to an implicit savepoint; MySQL, Oracle and SQL Server keep what ran before the error.
- MySQL `CREATE FUNCTION` failing with error 1418 on a server with binary logging: declare
  `DETERMINISTIC`, `NO SQL` or `READS SQL DATA`.
- Triggers firing triggers: SQL Server nests up to 32 levels; MySQL forbids a trigger from
  changing its own table.
