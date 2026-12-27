-- Query Store: the flight recorder for queries and plans (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sqlserver/querystore DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../../sql/seed/sqlserver.sql,sqlserver.sql
--
-- Query Store (2016+) records, inside each database, every query text, every plan the
-- optimizer produced for it, and run-time statistics per plan in time intervals
-- (executions, duration, CPU, reads). It survives restarts and plan cache flushes, so
-- "this query was fast last Tuesday" becomes something you can look up. Its best-known
-- use is plan regression: find the query whose new plan is slower and FORCE the old
-- plan. SQL Server 2022 turns it on by default for new databases.
-- Durations and ids differ on every run, so they are printed only; the checks look at
-- settings and at facts that are the same every time.

-- 1. Switch it on (a no-op on a new 2022 database, where it is already on) and set the
--    options. CURRENT means the database we are connected to. QUERY_CAPTURE_MODE = ALL
--    records every query; the default AUTO skips trivial and rare ones, which is what
--    you want in production but would hide this lesson's tiny queries.
ALTER DATABASE CURRENT SET QUERY_STORE = ON;
ALTER DATABASE CURRENT SET QUERY_STORE (
    OPERATION_MODE = READ_WRITE,
    QUERY_CAPTURE_MODE = ALL,
    DATA_FLUSH_INTERVAL_SECONDS = 60,
    INTERVAL_LENGTH_MINUTES = 15,
    MAX_STORAGE_SIZE_MB = 100,
    SIZE_BASED_CLEANUP_MODE = AUTO
);
ALTER DATABASE CURRENT SET QUERY_STORE CLEAR;   -- start this lesson from an empty store

-- desired_state is what you asked for; actual_state is what it runs as. They differ
-- when the store fills up (it switches itself to READ_ONLY) or hits an error.
-- check: query_store_options
SELECT desired_state_desc, actual_state_desc, query_capture_mode_desc,
       interval_length_minutes, max_storage_size_mb, size_based_cleanup_mode_desc
FROM sys.database_query_store_options;

-- 2. Run a workload. A parameterised query (sp_executesql) is one query with one plan. With
--    literals in the text, only very simple statements are parameterised for you; a query
--    with a join or a GROUP BY becomes a separate query for every literal.
GO
EXEC sp_executesql N'SELECT COUNT(*) AS orders_of_customer FROM orders WHERE customer_id = @c', N'@c INT', @c = 1;
EXEC sp_executesql N'SELECT COUNT(*) AS orders_of_customer FROM orders WHERE customer_id = @c', N'@c INT', @c = 2;
EXEC sp_executesql N'SELECT COUNT(*) AS orders_of_customer FROM orders WHERE customer_id = @c', N'@c INT', @c = 3;
GO

-- check: report_query
SELECT c.country, COUNT(DISTINCT o.order_id) AS orders, SUM(oi.quantity * oi.unit_price) AS revenue
FROM customers c
JOIN orders o       ON o.customer_id = c.customer_id
JOIN order_items oi ON oi.order_id = o.order_id
GROUP BY c.country
ORDER BY revenue DESC, c.country;

-- 3. What Query Store recorded. query_store_query_text holds the text,
--    query_store_query the query (with its parameterisation), query_store_plan each plan
--    and query_store_runtime_stats the numbers per plan per interval. Data is written to
--    disk every DATA_FLUSH_INTERVAL_SECONDS, but these views also show what is still in
--    memory.
-- show: captured_queries
SELECT q.query_id, p.plan_id, rs.count_executions,
       CAST(rs.avg_duration / 1000.0 AS DECIMAL(10,3)) AS avg_ms,
       rs.avg_logical_io_reads,
       LEFT(t.query_sql_text, 70) AS query_text
FROM sys.query_store_query_text t
JOIN sys.query_store_query q          ON q.query_text_id = t.query_text_id
JOIN sys.query_store_plan p           ON p.query_id = q.query_id
JOIN sys.query_store_runtime_stats rs ON rs.plan_id = p.plan_id
WHERE t.query_sql_text LIKE '%orders%' AND t.query_sql_text NOT LIKE '%query_store%'
ORDER BY q.query_id, p.plan_id;

-- Facts that do not vary: the parameterised query is ONE query, executed three times
-- with one plan.
-- check: parameterised_query_captured
SELECT COUNT(DISTINCT q.query_id) AS queries, COUNT(DISTINCT p.plan_id) AS plans, SUM(rs.count_executions) AS executions
FROM sys.query_store_query_text t
JOIN sys.query_store_query q          ON q.query_text_id = t.query_text_id
JOIN sys.query_store_plan p           ON p.query_id = q.query_id
JOIN sys.query_store_runtime_stats rs ON rs.plan_id = p.plan_id
WHERE t.query_sql_text LIKE '%orders_of_customer%' AND t.query_sql_text NOT LIKE '%query_store%';

GO

-- 4. Forcing a plan. When a query regresses (new statistics, a new index, a parameter
--    sniffing accident) and an older plan was better, sp_query_store_force_plan makes
--    the optimizer use that plan for the query from now on, without touching the
--    application. It shows up as is_forced_plan = 1, and force_failure_count rises if
--    the plan cannot be used any more (say, its index was dropped). Treat it as a
--    bandage: find out why the plan changed, then unforce.
--    Here we force the only plan of our parameterised query, just to see the mechanics.
DECLARE @query_id BIGINT, @plan_id BIGINT;
SELECT TOP (1) @query_id = q.query_id, @plan_id = p.plan_id
FROM sys.query_store_query_text t
JOIN sys.query_store_query q ON q.query_text_id = t.query_text_id
JOIN sys.query_store_plan p  ON p.query_id = q.query_id
WHERE t.query_sql_text LIKE '%orders_of_customer%' AND t.query_sql_text NOT LIKE '%query_store%'
ORDER BY p.plan_id;

EXEC sp_query_store_force_plan @query_id = @query_id, @plan_id = @plan_id;
GO

-- check: plan_forced
SELECT p.is_forced_plan, p.force_failure_count, p.plan_forcing_type_desc
FROM sys.query_store_query_text t
JOIN sys.query_store_query q ON q.query_text_id = t.query_text_id
JOIN sys.query_store_plan p  ON p.query_id = q.query_id
WHERE t.query_sql_text LIKE '%orders_of_customer%' AND t.query_sql_text NOT LIKE '%query_store%';

-- The forced plan is used; the query still returns the same answer.
-- check: forced_plan_same_result
EXEC sp_executesql N'SELECT COUNT(*) AS orders_of_customer FROM orders WHERE customer_id = @c', N'@c INT', @c = 1;
GO

-- 5. Query Store hints (2022): attach a query hint (OPTION (...)) to a query by its
--    query_id, again without changing the application's SQL. A query cannot have a
--    forced plan and hints at the same time (error 12457), so unforce first.
-- expect-error
DECLARE @query_id BIGINT;
SELECT TOP (1) @query_id = q.query_id
FROM sys.query_store_query_text t
JOIN sys.query_store_query q ON q.query_text_id = t.query_text_id
WHERE t.query_sql_text LIKE '%orders_of_customer%' AND t.query_sql_text NOT LIKE '%query_store%';

EXEC sp_query_store_set_hints @query_id = @query_id, @query_hints = N'OPTION (MAXDOP 1)';
GO

DECLARE @query_id BIGINT, @plan_id BIGINT;
SELECT TOP (1) @query_id = q.query_id, @plan_id = p.plan_id
FROM sys.query_store_query_text t
JOIN sys.query_store_query q ON q.query_text_id = t.query_text_id
JOIN sys.query_store_plan p  ON p.query_id = q.query_id
WHERE t.query_sql_text LIKE '%orders_of_customer%' AND t.query_sql_text NOT LIKE '%query_store%'
  AND p.is_forced_plan = 1;

EXEC sp_query_store_unforce_plan @query_id = @query_id, @plan_id = @plan_id;
EXEC sp_query_store_set_hints @query_id = @query_id, @query_hints = N'OPTION (MAXDOP 1)';
GO

-- check: query_store_hint
SELECT h.query_hint_text,
       (SELECT COUNT(*) FROM sys.query_store_plan WHERE is_forced_plan = 1) AS forced_plans
FROM sys.query_store_query_hints h
JOIN sys.query_store_query q      ON q.query_id = h.query_id
JOIN sys.query_store_query_text t ON t.query_text_id = q.query_text_id
WHERE t.query_sql_text LIKE '%orders_of_customer%';
GO

-- Remove the hint again.
DECLARE @query_id BIGINT;
SELECT TOP (1) @query_id = query_id FROM sys.query_store_query_hints;
EXEC sp_query_store_clear_hints @query_id = @query_id;
GO

-- check: undone
SELECT (SELECT COUNT(*) FROM sys.query_store_plan WHERE is_forced_plan = 1) AS forced_plans,
       (SELECT COUNT(*) FROM sys.query_store_query_hints)                   AS hints;

-- 6. Housekeeping. Query Store lives inside the user database and counts against its
--    size: watch current_storage_size_mb against max_storage_size_mb. When it is full it
--    turns itself READ_ONLY and stops recording (actual_state_desc shows it).
--    The built-in reports in SSMS ("Regressed Queries", "Top Resource Consuming
--    Queries") read the same views used here.
-- show: storage
SELECT actual_state_desc, current_storage_size_mb, max_storage_size_mb, readonly_reason
FROM sys.database_query_store_options;
