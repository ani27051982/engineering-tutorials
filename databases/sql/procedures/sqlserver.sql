-- Stored procedures, functions, error handling and triggers (SQL Server, T-SQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/procedures DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../seed/sqlserver.sql,sqlserver.sql.
--
-- Code that lives in the database: a FUNCTION returns a value (or a table) and is used
-- inside SQL; a PROCEDURE is EXECuted and may change data; a TRIGGER runs by itself when
-- rows change. CREATE FUNCTION/PROCEDURE/TRIGGER must each be alone in a batch, and a batch
-- that declares @variables is one unit, hence the GO lines.

-- Tables the code writes to.
CREATE TABLE salary_audit (
    audit_id   INT IDENTITY(1, 1) PRIMARY KEY,
    emp_id     INT           NOT NULL,
    old_salary DECIMAL(10,2) NOT NULL,
    new_salary DECIMAL(10,2) NOT NULL,
    changed_by NVARCHAR(128) NOT NULL,
    changed_at DATETIME2     NOT NULL
);

CREATE TABLE statement_log (
    log_id       INT IDENTITY(1, 1) PRIMARY KEY,
    event        VARCHAR(10) NOT NULL,
    rows_changed INT         NOT NULL
);

CREATE TABLE error_log (
    proc_name VARCHAR(30)   NOT NULL,
    emp_id    INT           NOT NULL,
    message   NVARCHAR(200) NOT NULL
);
GO

-- 1. A scalar function. It must be called with its schema (dbo.fn_order_total). Since
--    SQL Server 2019 simple scalar UDFs are inlined into the calling query; before that
--    they ran row by row and blocked parallel plans.
CREATE FUNCTION dbo.fn_order_total(@order_id INT) RETURNS DECIMAL(12,2)
AS
BEGIN
    DECLARE @total DECIMAL(12,2);
    SELECT @total = COALESCE(SUM(quantity * unit_price), 0)
    FROM dbo.order_items
    WHERE order_id = @order_id;
    RETURN @total;
END;
GO

-- check: order_totals
SELECT order_id, dbo.fn_order_total(order_id) AS total
FROM orders
WHERE order_id <= 5
ORDER BY order_id;

-- A function can be used anywhere an expression can, WHERE included (fine here, slow on
-- millions of rows when it is not inlined; a join would be set-based).
-- check: big_orders
SELECT order_id, dbo.fn_order_total(order_id) AS total
FROM orders
WHERE dbo.fn_order_total(order_id) >= 700
ORDER BY order_id;
GO

-- 2. An inline table-valued function: RETURNS TABLE AS RETURN (one SELECT). It behaves
--    like a view with parameters and is expanded into the calling query. (A multi-statement
--    TVF, RETURNS @t TABLE (...), fills a table variable and is usually slower.)
CREATE FUNCTION dbo.dept_employees(@dept_id INT)
RETURNS TABLE
AS
RETURN (
    SELECT emp_id, first_name, salary
    FROM dbo.employees
    WHERE dept_id = @dept_id
);
GO

-- check: dept_employees
SELECT emp_id, first_name, salary FROM dbo.dept_employees(6) ORDER BY emp_id;
GO

-- 3. Triggers. SQL Server triggers are always per STATEMENT: one firing however many rows
--    changed, with every old row in the pseudo-table "deleted" and every new row in
--    "inserted" (an UPDATE fills both). Code that assumes one row (SELECT @x = salary
--    FROM inserted) is the classic trigger bug. UPDATE(salary) is true when the statement
--    SET that column. The audit trigger joins old to new rows by the key:
CREATE TRIGGER dbo.trg_salary_audit
ON dbo.employees
AFTER UPDATE
AS
BEGIN
    SET NOCOUNT ON;   -- no extra "rows affected" messages for the caller
    IF UPDATE(salary)
        INSERT INTO dbo.salary_audit (emp_id, old_salary, new_salary, changed_by, changed_at)
        SELECT d.emp_id, d.salary, i.salary, SUSER_SNAME(), SYSDATETIME()
        FROM deleted d
        JOIN inserted i ON i.emp_id = d.emp_id
        WHERE i.salary <> d.salary;
END;
GO

-- Because every trigger is a statement trigger, "one log row per UPDATE" is just a count.
-- (Several AFTER triggers on one event fire in no guaranteed order; sp_settriggerorder
-- can pin the first and last.)
CREATE TRIGGER dbo.trg_salary_statement
ON dbo.employees
AFTER UPDATE
AS
BEGIN
    SET NOCOUNT ON;
    DECLARE @changed INT;
    IF UPDATE(salary)
    BEGIN
        SELECT @changed = COUNT(*)
        FROM deleted d JOIN inserted i ON i.emp_id = d.emp_id
        WHERE i.salary <> d.salary;
        IF @changed > 0
            INSERT INTO dbo.statement_log (event, rows_changed) VALUES ('UPDATE', @changed);
    END;
END;
GO

-- SQL Server has no BEFORE triggers. INSTEAD OF replaces the statement: the trigger gets
-- the would-be rows in "inserted" and does the real INSERT itself (that inner INSERT does
-- not fire the INSTEAD OF trigger again). Here it lower-cases every email on the way in.
CREATE TRIGGER dbo.trg_email_lower
ON dbo.employees
INSTEAD OF INSERT
AS
BEGIN
    SET NOCOUNT ON;
    INSERT INTO dbo.employees (emp_id, first_name, last_name, email, dept_id, manager_id,
                               job_title, salary, hire_date)
    SELECT emp_id, first_name, last_name, LOWER(email), dept_id, manager_id,
           job_title, salary, hire_date
    FROM inserted;
END;
GO

-- An UPDATE needs its own trigger: an AFTER trigger that corrects the rows just written.
-- The comparison is binary, because the default collation calls 'A' and 'a' equal. (Its own
-- UPDATE does not fire it again: RECURSIVE_TRIGGERS is OFF by default.)
CREATE TRIGGER dbo.trg_email_lower_upd
ON dbo.employees
AFTER UPDATE
AS
BEGIN
    SET NOCOUNT ON;
    IF UPDATE(email)
        UPDATE e
        SET email = LOWER(e.email)
        FROM dbo.employees e
        JOIN inserted i ON i.emp_id = e.emp_id
        WHERE e.email <> LOWER(e.email) COLLATE Latin1_General_BIN2;
END;
GO

-- 4. A procedure with input and OUTPUT parameters and its own error checks.
--    THROW raises error number >= 50000 with your message (severity 16); the statement
--    before THROW must end with ';'. @@ROWCOUNT is the number of rows the last statement hit.
CREATE PROCEDURE dbo.give_raise
    @emp_id     INT,
    @pct        DECIMAL(5,2),
    @new_salary DECIMAL(10,2) OUTPUT
AS
BEGIN
    SET NOCOUNT ON;
    IF @pct <= 0 OR @pct > 20
        THROW 50001, 'raise must be between 0 and 20 percent', 1;
    UPDATE dbo.employees
    SET salary = ROUND(salary * (1 + @pct / 100), 2)
    WHERE emp_id = @emp_id;
    IF @@ROWCOUNT = 0
        THROW 50002, 'employee not found', 1;
    SELECT @new_salary = salary FROM dbo.employees WHERE emp_id = @emp_id;
END;
GO

-- OUTPUT must be written at the call too, or the variable is silently not filled.
-- check: call_with_out_parameter
DECLARE @new DECIMAL(10,2);
EXEC dbo.give_raise @emp_id = 9, @pct = 10, @new_salary = @new OUTPUT;
SELECT @new AS new_salary;
GO

-- The checks inside the procedure stop bad calls.
-- expect-error
DECLARE @new DECIMAL(10,2);
EXEC dbo.give_raise @emp_id = 9, @pct = 50, @new_salary = @new OUTPUT;
GO
-- expect-error
DECLARE @new DECIMAL(10,2);
EXEC dbo.give_raise @emp_id = 999, @pct = 5, @new_salary = @new OUTPUT;
GO

-- 5. Catching errors: TRY...CATCH. ERROR_MESSAGE(), ERROR_NUMBER() and friends describe the
--    error inside CATCH. A caught error does not roll anything back by itself; with
--    SET XACT_ABORT ON an error dooms the open transaction (XACT_STATE() = -1).
CREATE PROCEDURE dbo.safe_raise
    @emp_id INT,
    @pct    DECIMAL(5,2)
AS
BEGIN
    SET NOCOUNT ON;
    DECLARE @new DECIMAL(10,2);
    BEGIN TRY
        EXEC dbo.give_raise @emp_id, @pct, @new OUTPUT;
    END TRY
    BEGIN CATCH
        INSERT INTO dbo.error_log (proc_name, emp_id, message)
        VALUES ('safe_raise', @emp_id, LEFT(ERROR_MESSAGE(), 200));
    END CATCH;
END;
GO

EXEC dbo.safe_raise 12, 50;
EXEC dbo.safe_raise 999, 5;

-- check: caught_errors
SELECT proc_name, emp_id, message FROM error_log ORDER BY emp_id;

-- The handler must not fail itself. error_log.message holds 200 characters, so a longer
-- message is cut before it is stored. A trigger with a 250-character error shows it.
GO
CREATE TRIGGER dbo.trg_long_error
ON dbo.employees
AFTER UPDATE
AS
BEGIN
    SET NOCOUNT ON;
    IF EXISTS (SELECT 1 FROM inserted WHERE emp_id = 3)
    BEGIN
        DECLARE @message NVARCHAR(300) = REPLICATE(N'é', 250);
        THROW 50003, @message, 1;
    END;
END;
GO

EXEC dbo.safe_raise 3, 5;
DROP TRIGGER dbo.trg_long_error;

-- check: long_error_is_cut
SELECT emp_id, LEN(message) AS stored_characters FROM error_log WHERE emp_id = 3;

-- 6. One UPDATE of four rows: the audit trigger fires once and inserts four rows from
--    deleted/inserted, the statement trigger one log row. Changing a job title does not
--    SET salary: UPDATE(salary) is false, so neither trigger writes anything.
UPDATE employees SET salary = salary + 1000 WHERE dept_id = 7;
UPDATE employees SET job_title = 'Senior Engineer' WHERE emp_id = 9;

-- check: salary_audit
SELECT emp_id, old_salary, new_salary
FROM salary_audit
ORDER BY emp_id, old_salary;

-- check: statement_log
SELECT event, rows_changed FROM statement_log ORDER BY log_id;

-- Who and when are recorded too (they vary, so they are shown, not checked).
-- show: audit_who_when
SELECT emp_id, changed_by, changed_at FROM salary_audit ORDER BY audit_id;

-- 7. The INSTEAD OF trigger at work: mixed-case email in, lower case stored.
INSERT INTO employees (emp_id, first_name, last_name, email, dept_id, manager_id,
                       job_title, salary, hire_date)
VALUES (21, 'Zoe', 'Park', 'Zoe.Park@Example.COM', 6, 5, 'Engineer', 90000, '2025-03-03');

-- check: before_trigger
SELECT emp_id, email FROM employees WHERE emp_id = 21;

-- An UPDATE of the email goes through a trigger too.
UPDATE employees SET email = 'Zoe.NEW@Example.COM' WHERE emp_id = 21;

-- check: before_trigger_update
SELECT emp_id, email FROM employees WHERE emp_id = 21;

-- 8. The catalog: the routines you wrote (type FN = scalar function, IF = inline table
--    function, TF = multi-statement table function, P = procedure) and the triggers.
-- check: routines
SELECT name AS routine_name,
       CASE WHEN type IN ('FN', 'IF', 'TF') THEN 'FUNCTION' ELSE 'PROCEDURE' END AS routine_type
FROM sys.objects
WHERE type IN ('FN', 'IF', 'TF', 'P')
  AND name IN ('fn_order_total', 'dept_employees', 'give_raise', 'safe_raise')
ORDER BY name;

-- show: triggers
SELECT t.name AS trigger_name, t.is_instead_of_trigger, e.type_desc AS event
FROM sys.triggers t JOIN sys.trigger_events e ON e.object_id = t.object_id
ORDER BY t.name;
