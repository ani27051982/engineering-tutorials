-- #temp tables, ##global temp tables, table variables and CTEs (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sqlserver/temptables DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../../sql/seed/sqlserver.sql,sqlserver.sql
--          (the "session: b" parts need a second sqlcmd window)
--
-- SQL Server gives you four ways to hold an intermediate result. They look alike and
-- behave very differently in scope (who can see it, for how long), statistics (whether
-- the optimizer knows how many rows are in it), recompiles and transactions. All of
-- them except the CTE live in tempdb, the shared scratch database of the instance.

-- 1. A local temp table (#name) belongs to the session that created it. It is dropped
--    when that session ends (or the procedure that created it returns). Nobody else can
--    see it, even under the same name: SQL Server adds a unique suffix to the real name
--    in tempdb.
SELECT emp_id, first_name, dept_id, salary
INTO #engineers
FROM employees
WHERE dept_id IN (2, 6, 7);

CREATE INDEX ix_engineers_dept ON #engineers (dept_id);   -- temp tables can have indexes

-- check: local_temp
SELECT dept_id, COUNT(*) AS people, SUM(salary) AS payroll
FROM #engineers GROUP BY dept_id ORDER BY dept_id;

-- It lives in tempdb, under a padded name with a suffix.
-- check: lives_in_tempdb
SELECT CASE WHEN OBJECT_ID('tempdb..#engineers') IS NOT NULL THEN 'yes' ELSE 'no' END AS in_tempdb,
       CASE WHEN EXISTS (SELECT 1 FROM tempdb.sys.tables
                         WHERE name LIKE '#engineers[_][_]%' AND LEN(name) > 100) THEN 'padded name' ELSE 'plain name' END AS real_name;

-- A second session does not see it.
GO
-- session: b
-- expect-error
SELECT COUNT(*) FROM #engineers;
GO
-- session: a

-- 2. A global temp table (##name) is visible to every session. It is dropped when its
--    creator's session ends and no other session is using it. Useful for quick
--    debugging; in application code two users running the same code collide on the name.
SELECT customer_id, customer_name INTO ##shared_customers FROM customers WHERE country = 'UK';

-- session: b
-- check: global_temp_other_session
SELECT customer_name FROM ##shared_customers ORDER BY customer_name;
GO

-- session: a

-- 3. A table variable (@name) lives only until the end of the BATCH (or procedure).
--    The surprise: it is NOT part of transactions. ROLLBACK undoes the rows in the #temp
--    table and leaves the rows in the table variable. That makes table variables the
--    tool for keeping a log of what happened in a transaction you are about to roll back.
DECLARE @audit TABLE (msg VARCHAR(50));
CREATE TABLE #work (msg VARCHAR(50));

BEGIN TRANSACTION;
    INSERT INTO @audit VALUES ('table variable row');
    INSERT INTO #work  VALUES ('temp table row');
ROLLBACK;

-- check: rollback_ignores_table_variable
SELECT (SELECT COUNT(*) FROM @audit) AS table_variable_rows,
       (SELECT COUNT(*) FROM #work)  AS temp_table_rows;
GO

-- The table variable is gone after GO; the #temp table is still there.
-- expect-error
SELECT * FROM @audit;
GO

-- check: temp_table_outlives_batch
SELECT COUNT(*) AS rows_in_work FROM #work;
GO

-- 4. Statistics. A #temp table gets auto-created column statistics like a real table, so
--    the optimizer knows how many rows match a filter. A table variable never has
--    column statistics. Its row COUNT used to be guessed as 1 at compile time (a classic
--    cause of terrible plans with big table variables); since SQL Server 2019 at
--    compatibility level 150+, "table variable deferred compilation" uses the real row
--    count of the first execution, but still no distribution statistics.
--    Filtering #engineers on salary makes the optimizer create a statistic on it:
-- check: filter_temp
SELECT COUNT(*) AS seniors FROM #engineers WHERE salary >= 110000;

-- check: auto_created_stats
SELECT COUNT(*) AS stats_on_temp_table
FROM tempdb.sys.stats
WHERE object_id = OBJECT_ID('tempdb..#engineers') AND auto_created = 1;

-- The database's compatibility level decides which table variable behaviour you get.
-- check: compatibility_level
SELECT compatibility_level FROM sys.databases WHERE name = DB_NAME();

-- 5. Recompiles. Statements that use a #temp table inside a procedure are recompiled
--    when enough rows change in it (the statistics change), which is how they get good
--    plans, at a CPU cost on very busy procedures. Statements on table variables are not
--    recompiled for that reason. Use OPTION (RECOMPILE) on a statement when you want a
--    fresh plan with the real row counts every time. No result to check here; watch
--    sys.dm_exec_query_stats.plan_generation_num or the sql_statement_recompile event.

-- 6. A temp table created in a procedure is visible to procedures it calls, and dropped
--    when the creating procedure returns.
GO
CREATE OR ALTER PROCEDURE fill_bonus
AS
BEGIN
    SET NOCOUNT ON;
    INSERT INTO #bonus (emp_id, bonus)               -- the caller's #bonus
    SELECT emp_id, salary * 0.05 FROM employees WHERE dept_id = 5;
END;
GO

CREATE OR ALTER PROCEDURE bonus_report
AS
BEGIN
    SET NOCOUNT ON;
    CREATE TABLE #bonus (emp_id INT PRIMARY KEY, bonus DECIMAL(10,2));
    EXEC fill_bonus;
    SELECT b.emp_id, e.first_name, b.bonus
    FROM #bonus b JOIN employees e ON e.emp_id = b.emp_id
    ORDER BY b.emp_id;
END;
GO

-- check: temp_table_in_nested_proc
EXEC bonus_report;

-- #bonus was dropped when bonus_report returned.
-- check: dropped_after_proc
SELECT CASE WHEN OBJECT_ID('tempdb..#bonus') IS NULL THEN 'dropped' ELSE 'still there' END AS bonus_table;

-- 7. A CTE is not a table at all: it is a named subquery, expanded into the statement
--    wherever it is referenced. Reference it twice and it is evaluated twice. With a
--    non-deterministic function like NEWID() the two references even disagree. Store
--    the result in a #temp table when you need it computed once.
-- check: cte_evaluated_per_reference
WITH pick AS (SELECT NEWID() AS token)
SELECT CASE WHEN (SELECT token FROM pick) = (SELECT token FROM pick) THEN 'same' ELSE 'different' END AS two_references;

SELECT NEWID() AS token INTO #pick;

-- check: temp_table_evaluated_once
SELECT CASE WHEN (SELECT token FROM #pick) = (SELECT token FROM #pick) THEN 'same' ELSE 'different' END AS two_references;

-- 8. tempdb is shared by every database and session on the instance: temp tables, table
--    variables, sorts and hashes that spill, the version store for snapshot isolation.
--    Watch it like any other database. This session's allocations so far:
-- show: tempdb_usage
SELECT session_id, user_objects_alloc_page_count, internal_objects_alloc_page_count
FROM sys.dm_db_session_space_usage
WHERE session_id = @@SPID;

-- A last gotcha: temp table columns get tempdb's default collation, not your database's.
-- If the two differ, joining a #temp text column to a real table fails with a collation
-- conflict. Declare such columns with COLLATE DATABASE_DEFAULT.
CREATE TABLE #names (name VARCHAR(50) COLLATE DATABASE_DEFAULT);
INSERT INTO #names SELECT first_name FROM employees WHERE emp_id <= 3;

-- check: collate_database_default
SELECT e.emp_id, n.name FROM #names n JOIN employees e ON e.first_name = n.name ORDER BY e.emp_id;

DROP TABLE ##shared_customers;
