-- Operations: backup and restore, replication status, statistics and tuning (SQL Server 2022)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/operations DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../seed/sqlserver.sql,sqlserver.sql, as a member of sysadmin
--          (or db_backupoperator plus VIEW SERVER STATE).
--
-- SQL Server backups ARE SQL statements, so this script takes a real one: BACKUP DATABASE
-- to a file in the container's data folder, then RESTORE VERIFYONLY to prove the file is
-- readable. It also runs a table-level safety copy, the views that show replication state,
-- and the statistics the optimizer uses. Anything that differs from server to server is
-- under "-- show:", not checked.

-- 1. A table to work on: 500 orders with a skewed priority column
--    (priority 1: 50 rows, 2: 75 rows, 3: 125 rows, 4: 250 rows).
CREATE TABLE perf_orders (
    order_id    INT           PRIMARY KEY,
    customer_id INT           NOT NULL,
    priority    INT           NOT NULL,
    amount      DECIMAL(10,2) NOT NULL,
    created_on  DATE          NOT NULL
);

WITH g (n) AS (
    SELECT 1 UNION ALL SELECT n + 1 FROM g WHERE n < 500
)
INSERT INTO perf_orders (order_id, customer_id, priority, amount, created_on)
SELECT n,
       n % 50 + 1,
       CASE WHEN n <= 50 THEN 1 WHEN n <= 125 THEN 2 WHEN n <= 250 THEN 3 ELSE 4 END,
       (n * 37) % 1000 + 0.50,
       DATEADD(DAY, n % 365, CAST('2025-01-01' AS DATE))
FROM g
OPTION (MAXRECURSION 500);

CREATE INDEX ix_perf_priority ON perf_orders (priority);

-- 2. A safety copy before a risky change. Not a backup (it lives in the same database and
--    dies with it), but the cheapest undo for one table, and a model of the backup rule:
--    a copy is only useful if you have checked it and know how to put it back.
SELECT * INTO perf_orders_copy FROM perf_orders;

-- check: safety_copy_matches
SELECT (SELECT COUNT(*) FROM perf_orders)        AS live_rows,
       (SELECT COUNT(*) FROM perf_orders_copy)   AS copy_rows,
       (SELECT SUM(amount) FROM perf_orders)      AS live_amount,
       (SELECT SUM(amount) FROM perf_orders_copy) AS copy_amount;

-- The accident: a DELETE with the wrong WHERE.
DELETE FROM perf_orders WHERE priority = 4;

-- check: after_accidental_delete
SELECT COUNT(*) AS rows_left, SUM(amount) AS amount_left FROM perf_orders;

-- The restore: put back only the rows that are missing.
INSERT INTO perf_orders
SELECT c.* FROM perf_orders_copy c
WHERE NOT EXISTS (SELECT 1 FROM perf_orders o WHERE o.order_id = c.order_id);

-- check: after_restore_from_copy
SELECT COUNT(*) AS live_rows, SUM(amount) AS live_amount,
       SUM(CASE WHEN priority = 4 THEN 1 ELSE 0 END) AS priority_4_rows
FROM perf_orders;

DROP TABLE perf_orders_copy;
GO

-- 3. A real full backup. COPY_ONLY keeps it out of the regular backup chain (it does not
--    reset the differential base), CHECKSUM verifies every page while reading, and INIT
--    overwrites the file if the lesson runs again. The path is inside the container.
--    BACKUP cannot run inside a transaction.
DECLARE @db   SYSNAME       = DB_NAME();
DECLARE @file NVARCHAR(260) = N'/var/opt/mssql/data/' + @db + N'_lesson.bak';
BACKUP DATABASE @db TO DISK = @file WITH COPY_ONLY, INIT, FORMAT, CHECKSUM;
-- A backup you have not restored is a hope. VERIFYONLY reads the whole file and checks
-- the page checksums without restoring it (a real test restores it to another name).
RESTORE VERIFYONLY FROM DISK = @file WITH CHECKSUM;
GO

-- msdb keeps the history of every backup taken on the instance.
-- type D = full database, I = differential, L = log.
-- check: last_backup
SELECT TOP 1 type, is_copy_only, has_backup_checksums
FROM msdb.dbo.backupset
WHERE database_name = DB_NAME()
ORDER BY backup_set_id DESC;

-- show: backup_file
SELECT TOP 1 f.physical_device_name, s.backup_size, s.recovery_model
FROM msdb.dbo.backupset s
JOIN msdb.dbo.backupmediafamily f ON f.media_set_id = s.media_set_id
WHERE s.database_name = DB_NAME()
ORDER BY s.backup_set_id DESC;

-- The recovery model decides what can be restored: SIMPLE allows only full and
-- differential backups; FULL also keeps the log for log backups and point-in-time restore.
-- New databases copy it from model.
-- show: recovery_model
SELECT name, recovery_model_desc, log_reuse_wait_desc FROM sys.databases WHERE name = DB_NAME();

-- 4. Replication and high availability state.
--    Always On availability groups (the main HA feature) need IsHadrEnabled = 1; their
--    replicas and lag are in sys.dm_hadr_* views. Transactional replication marks published
--    databases; log shipping keeps its state in msdb.
-- show: hadr_enabled
SELECT CAST(SERVERPROPERTY('IsHadrEnabled') AS INT) AS is_hadr_enabled,
       CAST(DATABASEPROPERTYEX(DB_NAME(), 'IsPublished') AS INT) AS is_published;

-- show: availability_replicas
SELECT DB_NAME(database_id) AS db, synchronization_state_desc, log_send_queue_size, redo_queue_size
FROM sys.dm_hadr_database_replica_states;

-- 5. Statistics: AUTO_UPDATE_STATISTICS refreshes them when enough rows change, and only
--    when a query needs them. Up to 500 rows that takes 500 changes; for a table of n rows
--    above that, the smaller of 500 + 20% and SQRT(1000 * n). After a bulk load, update them
--    yourself; FULLSCAN reads every row instead of a sample.
UPDATE STATISTICS perf_orders ix_perf_priority WITH FULLSCAN;

-- check: stats_row_estimate
SELECT sp.rows AS estimated_rows
FROM sys.stats s
CROSS APPLY sys.dm_db_stats_properties(s.object_id, s.stats_id) AS sp
WHERE s.object_id = OBJECT_ID('perf_orders') AND s.name = 'ix_perf_priority';

-- The histogram has up to 200 steps; each step's EQ_ROWS counts its upper value, and
-- DISTINCT_RANGE_ROWS counts other values between steps (none here).
-- check: stats_distinct_priorities
SELECT COUNT(*) + CAST(SUM(h.distinct_range_rows) AS INT) AS distinct_values
FROM sys.stats s
CROSS APPLY sys.dm_db_stats_histogram(s.object_id, s.stats_id) AS h
WHERE s.object_id = OBJECT_ID('perf_orders') AND s.name = 'ix_perf_priority';

-- check: stats_histogram
SELECT CAST(h.range_high_key AS INT) AS priority,
       ROUND(CAST(h.equal_rows AS DECIMAL(10,2)) / 500, 2) AS fraction
FROM sys.stats s
CROSS APPLY sys.dm_db_stats_histogram(s.object_id, s.stats_id) AS h
WHERE s.object_id = OBJECT_ID('perf_orders') AND s.name = 'ix_perf_priority'
ORDER BY priority;

-- The same in the classic form: DBCC SHOW_STATISTICS (header, density, histogram).
-- show: show_statistics
DBCC SHOW_STATISTICS ('perf_orders', ix_perf_priority) WITH HISTOGRAM;

-- With 500 narrow rows the whole table is a few pages, so SQL Server may scan the
-- clustered index even for the rare value: a key lookup per row would cost more.
GO
SET SHOWPLAN_TEXT ON;
GO
-- show: plan_rare_value
SELECT * FROM perf_orders WHERE priority = 1;
GO
-- show: plan_common_value
SELECT * FROM perf_orders WHERE priority = 4;
GO
SET SHOWPLAN_TEXT OFF;
GO

-- Every change to the leading column counts toward the next automatic update.
UPDATE perf_orders SET priority = priority WHERE priority = 3;

-- check: modifications_since_update
SELECT sp.modification_counter
FROM sys.stats s
CROSS APPLY sys.dm_db_stats_properties(s.object_id, s.stats_id) AS sp
WHERE s.object_id = OBJECT_ID('perf_orders') AND s.name = 'ix_perf_priority';

UPDATE STATISTICS perf_orders ix_perf_priority WITH FULLSCAN;

-- check: modifications_after_stats_update
SELECT sp.modification_counter
FROM sys.stats s
CROSS APPLY sys.dm_db_stats_properties(s.object_id, s.stats_id) AS sp
WHERE s.object_id = OBJECT_ID('perf_orders') AND s.name = 'ix_perf_priority';

-- 6. Finding slow queries. There is no slow query log; use Query Store (on by default for
--    new databases since 2022), the DMVs below for what is in the plan cache now, and
--    Extended Events sessions for tracing.
-- show: query_store
SELECT actual_state_desc, query_capture_mode_desc FROM sys.database_query_store_options;

-- show: top_queries
SELECT TOP 5 qs.execution_count, CAST(qs.total_elapsed_time / 1000.0 AS DECIMAL(12,3)) AS total_ms,
       LEFT(t.text, 40) AS query_start
FROM sys.dm_exec_query_stats qs
CROSS APPLY sys.dm_exec_sql_text(qs.sql_handle) t
WHERE t.dbid = DB_ID() AND t.text LIKE '%perf_orders%'
ORDER BY qs.total_elapsed_time DESC;

-- Indexes the optimizer wished it had (reset at restart; review, do not create blindly).
-- show: missing_indexes
SELECT d.statement, d.equality_columns, d.inequality_columns
FROM sys.dm_db_missing_index_details d
WHERE d.database_id = DB_ID();

-- Who is running what right now, and what are they waiting for.
-- show: active_requests
SELECT session_id, status, command, wait_type
FROM sys.dm_exec_requests
WHERE database_id = DB_ID() AND session_id <> @@SPID;
