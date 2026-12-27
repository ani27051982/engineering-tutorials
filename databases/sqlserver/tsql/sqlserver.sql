-- T-SQL basics: variables, control flow, TRY...CATCH, table types, dynamic SQL (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sqlserver/tsql DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../../sql/seed/sqlserver.sql,sqlserver.sql
--
-- T-SQL is SQL Server's procedural dialect. Unlike PL/SQL there is no separate engine
-- and no block structure: a script is a series of BATCHES separated by GO (a client
-- command, not T-SQL), and a variable lives only until the end of its batch. That is why
-- every block below that uses variables is its own batch. The blocks write what they
-- computed into lesson_log, and the checks read that table afterwards.

SET NOCOUNT ON;
CREATE TABLE lesson_log (
    seq   INT IDENTITY PRIMARY KEY,
    topic VARCHAR(30)  NOT NULL,
    msg   VARCHAR(200) NOT NULL
);
GO

-- 1. Variables. DECLARE gives a type and (optionally) a value; SET assigns one value;
--    SELECT can assign several at once. Two classic traps with SELECT @x = ...:
--    * if the query returns several rows, @x silently gets the value of the LAST one;
--    * if it returns no rows, @x keeps its OLD value (it does not become NULL).
--    SET @x = (subquery) raises an error for several rows and gives NULL for none.
DECLARE @name   VARCHAR(50),
        @salary DECIMAL(10,2),
        @raise  DECIMAL(4,2) = 0.10;         -- inline initialisation (2008+)

SELECT @name = first_name, @salary = salary FROM employees WHERE emp_id = 9;
INSERT INTO lesson_log (topic, msg)
VALUES ('variables', CONCAT(@name, ' ', @salary, ' -> ', CAST(@salary * (1 + @raise) AS DECIMAL(10,2))));

SELECT @name = first_name FROM employees WHERE dept_id = 6 ORDER BY emp_id;
INSERT INTO lesson_log (topic, msg) VALUES ('variables', CONCAT('several rows, SELECT keeps the last: ', @name));

SELECT @name = first_name FROM employees WHERE emp_id = 999;
INSERT INTO lesson_log (topic, msg) VALUES ('variables', CONCAT('no rows, SELECT keeps the old value: ', @name));

SET @name = (SELECT first_name FROM employees WHERE emp_id = 999);
INSERT INTO lesson_log (topic, msg) VALUES ('variables', CONCAT('no rows, SET makes it NULL: ', ISNULL(@name, 'NULL')));
GO

-- A variable does not survive GO: this batch has never heard of @name.
-- expect-error
SELECT @name AS from_previous_batch;
GO

-- check: variables
SELECT msg FROM lesson_log WHERE topic = 'variables' ORDER BY seq;
GO

-- 2. IF ... ELSE and WHILE. Without BEGIN ... END, IF and WHILE control only the next
--    single statement. There is no FOR loop: WHILE with a counter, plus BREAK and
--    CONTINUE. (Loops over rows are usually better written as one set-based statement.)
DECLARE @i INT = 0, @total INT = 0, @list VARCHAR(50) = '';

WHILE @i < 10
BEGIN
    SET @i += 1;
    IF @i % 2 = 0
        CONTINUE;                            -- skip even numbers
    IF @i > 7
        BREAK;                               -- stop at 9
    SET @total += @i;
    SET @list += CAST(@i AS VARCHAR(5)) + ' ';
END;

INSERT INTO lesson_log (topic, msg) VALUES ('control', CONCAT('odd numbers below 8: ', RTRIM(@list), ' sum ', @total));

IF EXISTS (SELECT 1 FROM employees WHERE dept_id IS NULL)
BEGIN
    INSERT INTO lesson_log (topic, msg)
    SELECT 'control', CONCAT('no department: ', first_name) FROM employees WHERE dept_id IS NULL;
END
ELSE
    INSERT INTO lesson_log (topic, msg) VALUES ('control', 'everyone has a department');
GO

-- check: control_flow
SELECT msg FROM lesson_log WHERE topic = 'control' ORDER BY seq;
GO

-- 3. TRY ... CATCH. An error inside TRY jumps to CATCH, where ERROR_NUMBER(),
--    ERROR_MESSAGE(), ERROR_SEVERITY(), ERROR_LINE() and ERROR_PROCEDURE() describe it.
--    THROW (2012+) raises an error: with arguments a new one (number >= 50000), without
--    arguments it re-throws the caught error unchanged. The statement before THROW must
--    end with a semicolon, or THROW is parsed as an alias.
BEGIN TRY
    INSERT INTO employees (emp_id, first_name, last_name, email, dept_id, manager_id, job_title, salary, hire_date)
    VALUES (1, 'Dup', 'Key', 'dup@example.com', 1, NULL, 'Tester', 1, '2025-01-01');
END TRY
BEGIN CATCH
    INSERT INTO lesson_log (topic, msg)
    VALUES ('try_catch', CONCAT('error ', ERROR_NUMBER(), ', severity ', ERROR_SEVERITY()));
END CATCH;

BEGIN TRY
    DECLARE @ratio INT = 1 / 0;
END TRY
BEGIN CATCH
    INSERT INTO lesson_log (topic, msg) VALUES ('try_catch', CONCAT('error ', ERROR_NUMBER(), ': ', ERROR_MESSAGE()));
END CATCH;

BEGIN TRY
    IF NOT EXISTS (SELECT 1 FROM departments WHERE dept_id = 42)
        THROW 50001, 'Department 42 does not exist', 1;
END TRY
BEGIN CATCH
    INSERT INTO lesson_log (topic, msg) VALUES ('try_catch', CONCAT('error ', ERROR_NUMBER(), ': ', ERROR_MESSAGE()));
END CATCH;
GO

-- check: try_catch
SELECT msg FROM lesson_log WHERE topic = 'try_catch' ORDER BY seq;
GO

-- 4. Transactions and errors. Most run-time errors do NOT roll back the transaction or
--    even stop the batch: the failing statement is undone and the next one runs. The
--    robust pattern is SET XACT_ABORT ON (any error dooms and rolls back the
--    transaction, except a RAISERROR outside TRY: use THROW) plus TRY...CATCH that rolls
--    back if XACT_STATE() <> 0 and re-throws.
CREATE TABLE accounts (account_id INT PRIMARY KEY, balance DECIMAL(10,2) NOT NULL CHECK (balance >= 0));
INSERT INTO accounts VALUES (1, 100), (2, 50);
GO

CREATE OR ALTER PROCEDURE transfer @from INT, @to INT, @amount DECIMAL(10,2)
AS
BEGIN
    SET NOCOUNT ON;      -- no "1 row affected" message per statement: less chatter, and
                         -- some drivers mistake those messages for result sets
    SET XACT_ABORT ON;
    BEGIN TRY
        IF @amount IS NULL OR @amount <= 0
            THROW 50002, 'The amount must be positive', 1;
        BEGIN TRANSACTION;
        UPDATE accounts SET balance = balance + @amount WHERE account_id = @to;
        IF @@ROWCOUNT <> 1 THROW 50003, 'The receiving account does not exist', 1;
        UPDATE accounts SET balance = balance - @amount WHERE account_id = @from;   -- CHECK may fail
        IF @@ROWCOUNT <> 1 THROW 50003, 'The paying account does not exist', 1;
        COMMIT;
    END TRY
    BEGIN CATCH
        IF XACT_STATE() <> 0 ROLLBACK;
        THROW;                               -- re-throw: the caller must learn it failed
    END CATCH;
END;
GO

EXEC transfer @from = 1, @to = 2, @amount = 30;
GO

-- Too much: the CHECK fails on the second UPDATE, the first UPDATE is rolled back too,
-- and the error reaches the client.
-- expect-error
EXEC transfer @from = 2, @to = 1, @amount = 500;
GO

-- An account that does not exist: updating 0 rows is not an error, so without the
-- @@ROWCOUNT test the money would leave account 1 and arrive nowhere.
-- expect-error
EXEC transfer @from = 1, @to = 99, @amount = 30;
GO

-- A negative amount would move money the other way.
-- expect-error
EXEC transfer @from = 1, @to = 2, @amount = -30;
GO

-- check: transfer_atomic
SELECT account_id, balance, @@TRANCOUNT AS open_transactions FROM accounts ORDER BY account_id;
GO

-- 5. What TRY...CATCH cannot catch: a missing table is a compile error of the statement
--    (deferred name resolution), raised at the same level as the TRY, so the CATCH never
--    runs and the batch fails. The same error one level down (dynamic SQL, a procedure)
--    is caught.
-- expect-error
BEGIN TRY
    SELECT * FROM no_such_table;
END TRY
BEGIN CATCH
    INSERT INTO lesson_log (topic, msg) VALUES ('uncatchable', 'never logged');
END CATCH;
GO

BEGIN TRY
    EXEC sp_executesql N'SELECT * FROM no_such_table';
END TRY
BEGIN CATCH
    INSERT INTO lesson_log (topic, msg) VALUES ('uncatchable', CONCAT('one level down: error ', ERROR_NUMBER()));
END CATCH;
GO

-- check: compile_errors
SELECT msg FROM lesson_log WHERE topic = 'uncatchable' ORDER BY seq;
GO

-- 6. Table types and table-valued parameters. A user-defined table type lets a client
--    send many rows to a procedure in one call (instead of one call per row, or a
--    comma-separated string). TVPs are READONLY inside the procedure.
CREATE TYPE dbo.id_list AS TABLE (id INT PRIMARY KEY);
GO

CREATE OR ALTER PROCEDURE employees_by_ids @ids dbo.id_list READONLY
AS
BEGIN
    SET NOCOUNT ON;
    SELECT e.emp_id, e.first_name, e.job_title
    FROM employees e
    JOIN @ids i ON i.id = e.emp_id
    ORDER BY e.emp_id;
END;
GO

-- check: table_valued_parameter
DECLARE @wanted dbo.id_list;
INSERT INTO @wanted (id) VALUES (3), (11), (17);
EXEC employees_by_ids @ids = @wanted;
GO

-- 7. Dynamic SQL. sp_executesql runs a string with typed PARAMETERS, so values are never
--    glued into the SQL text. That prevents SQL injection and lets SQL Server reuse one
--    cached plan for every value. EXEC('...' + @value) does neither.
--    The user input below is the classic injection string.
DECLARE @user_input NVARCHAR(100) = N''' OR 1 = 1 --';
DECLARE @sql NVARCHAR(400), @found INT;

-- wrong: concatenation turns the input into SQL, the WHERE becomes always true
SET @sql = N'SELECT @n = COUNT(*) FROM customers WHERE customer_name = ''' + @user_input + N'''';
EXEC sp_executesql @sql, N'@n INT OUTPUT', @n = @found OUTPUT;
INSERT INTO lesson_log (topic, msg) VALUES ('dynamic', CONCAT('concatenated input matched ', @found, ' customers'));

-- right: the input is a parameter value, compared as text
SET @sql = N'SELECT @n = COUNT(*) FROM customers WHERE customer_name = @name';
EXEC sp_executesql @sql, N'@name NVARCHAR(100), @n INT OUTPUT', @name = @user_input, @n = @found OUTPUT;
INSERT INTO lesson_log (topic, msg) VALUES ('dynamic', CONCAT('parameterised input matched ', @found, ' customers'));

-- Identifiers (table and column names) cannot be parameters. Check them against a
-- whitelist or the catalog and wrap them in QUOTENAME.
DECLARE @column SYSNAME = N'country';
IF COL_LENGTH('dbo.customers', @column) IS NOT NULL
BEGIN
    SET @sql = N'SELECT @n = COUNT(DISTINCT ' + QUOTENAME(@column) + N') FROM dbo.customers';
    EXEC sp_executesql @sql, N'@n INT OUTPUT', @n = @found OUTPUT;
    INSERT INTO lesson_log (topic, msg) VALUES ('dynamic', CONCAT('distinct ', @column, ': ', @found));
END;
GO

-- check: dynamic_sql
SELECT msg FROM lesson_log WHERE topic = 'dynamic' ORDER BY seq;
