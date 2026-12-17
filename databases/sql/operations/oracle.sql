-- Operations: backup and restore, replication status, statistics and tuning (Oracle 23ai)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/operations DB=oracle   (from databases/)
-- By hand: sqlplus lesson_user/pw@//localhost:1521/FREEPDB1 @oracle.sql (seed first).
--          Needs SELECT on the V$ views and the Data Pump roles (the runner's lesson user
--          has the DBA role).
--
-- Physical backups (RMAN) run outside SQL: see README.md for the commands. This script runs
-- the parts that are SQL: a table-level safety copy, a Data Pump export started from PL/SQL,
-- the views that show archiving and Data Guard state, and optimizer statistics. Anything
-- that differs from server to server is under "-- show:", not checked.

-- 1. A table to work on: 500 orders with a skewed priority column
--    (priority 1: 50 rows, 2: 75 rows, 3: 125 rows, 4: 250 rows).
CREATE TABLE perf_orders (
    order_id    NUMBER(10)   PRIMARY KEY,
    customer_id NUMBER(10)   NOT NULL,
    priority    NUMBER(10)   NOT NULL,
    amount      NUMBER(10,2) NOT NULL,
    created_on  DATE         NOT NULL
);

INSERT INTO perf_orders (order_id, customer_id, priority, amount, created_on)
SELECT n,
       MOD(n, 50) + 1,
       CASE WHEN n <= 50 THEN 1 WHEN n <= 125 THEN 2 WHEN n <= 250 THEN 3 ELSE 4 END,
       MOD(n * 37, 1000) + 0.50,
       DATE '2025-01-01' + MOD(n, 365)
FROM (SELECT LEVEL AS n FROM dual CONNECT BY LEVEL <= 500);
COMMIT;

CREATE INDEX ix_perf_priority ON perf_orders (priority);

-- 2. A safety copy before a risky change. Not a backup (it lives in the same database and
--    dies with it), but the cheapest undo for one table, and a model of the backup rule:
--    a copy is only useful if you have checked it and know how to put it back.
--    (Oracle also has Flashback Query, AS OF TIMESTAMP, to read the old rows from undo
--    for a while, and FLASHBACK TABLE ... TO BEFORE DROP from the recycle bin.)
CREATE TABLE perf_orders_copy AS SELECT * FROM perf_orders;

-- check: safety_copy_matches
SELECT (SELECT COUNT(*) FROM perf_orders)        AS live_rows,
       (SELECT COUNT(*) FROM perf_orders_copy)   AS copy_rows,
       (SELECT SUM(amount) FROM perf_orders)      AS live_amount,
       (SELECT SUM(amount) FROM perf_orders_copy) AS copy_amount
FROM dual;

-- The accident: a DELETE with the wrong WHERE, committed.
DELETE FROM perf_orders WHERE priority = 4;
COMMIT;

-- check: after_accidental_delete
SELECT COUNT(*) AS rows_left, SUM(amount) AS amount_left FROM perf_orders;

-- The restore: put back only the rows that are missing.
INSERT INTO perf_orders
SELECT c.* FROM perf_orders_copy c
WHERE NOT EXISTS (SELECT 1 FROM perf_orders o WHERE o.order_id = c.order_id);
COMMIT;

-- check: after_restore_from_copy
SELECT COUNT(*) AS live_rows, SUM(amount) AS live_amount,
       SUM(CASE WHEN priority = 4 THEN 1 ELSE 0 END) AS priority_4_rows
FROM perf_orders;

DROP TABLE perf_orders_copy PURGE;

-- 3. A logical backup from SQL: Data Pump (the engine behind the expdp command) has a
--    PL/SQL API. This exports one table to a dump file in the DATA_PUMP_DIR directory on
--    the database server; impdp (or DBMS_DATAPUMP with operation 'IMPORT') reads it back.
CREATE TABLE ops_job_result (job_state VARCHAR2(30));

DECLARE
    h     NUMBER;
    state VARCHAR2(30);
BEGIN
    h := DBMS_DATAPUMP.OPEN(operation => 'EXPORT', job_mode => 'TABLE');
    DBMS_DATAPUMP.ADD_FILE(h, 't_sql_operations_perf.dmp', 'DATA_PUMP_DIR', reusefile => 1);
    DBMS_DATAPUMP.ADD_FILE(h, 't_sql_operations_perf.log', 'DATA_PUMP_DIR', reusefile => 1,
                           filetype => DBMS_DATAPUMP.KU$_FILE_TYPE_LOG_FILE);
    DBMS_DATAPUMP.METADATA_FILTER(h, 'NAME_EXPR', 'IN (''PERF_ORDERS'')');
    DBMS_DATAPUMP.START_JOB(h);
    DBMS_DATAPUMP.WAIT_FOR_JOB(h, state);
    INSERT INTO ops_job_result VALUES (state);
    COMMIT;
END;
/

-- check: datapump_export
SELECT job_state FROM ops_job_result;

-- 4. Backup and replication state, from SQL.
--    ARCHIVELOG mode keeps every filled redo log; without it RMAN can only take cold
--    (database closed) backups and there is no point-in-time recovery. This Free lab
--    container runs NOARCHIVELOG.
-- show: archiving
SELECT log_mode, database_role, force_logging, flashback_on FROM v$database;

-- RMAN records its work in the control file; empty until RMAN has run.
-- show: rman_history
SELECT input_type, status, start_time FROM v$rman_backup_job_details ORDER BY start_time;

-- Data Guard (a physical standby fed with redo) shows here on the primary; the standby
-- reports its apply lag in V$DATAGUARD_STATS. GoldenGate (logical replication) has its own
-- processes and views.
-- show: dataguard_destinations
SELECT dest_id, status, target, destination FROM v$archive_dest
WHERE status <> 'INACTIVE' ORDER BY dest_id;

-- 5. Statistics: DBMS_STATS gathers what the optimizer uses. A nightly maintenance job
--    gathers stale statistics automatically; after a bulk load gather them yourself.
--    METHOD_OPT asks for a frequency histogram on priority (one bucket per value).
BEGIN
    DBMS_STATS.GATHER_TABLE_STATS(
        ownname    => USER,
        tabname    => 'PERF_ORDERS',
        method_opt => 'FOR ALL COLUMNS SIZE 1 FOR COLUMNS priority SIZE 254');
END;
/

-- check: stats_row_estimate
SELECT num_rows AS estimated_rows FROM user_tables WHERE table_name = 'PERF_ORDERS';

-- check: stats_distinct_priorities
SELECT num_distinct AS distinct_values
FROM user_tab_col_statistics
WHERE table_name = 'PERF_ORDERS' AND column_name = 'PRIORITY';

-- A frequency histogram stores each value with a cumulative row count.
-- check: stats_histogram
SELECT endpoint_value AS priority,
       ROUND((endpoint_number - COALESCE(LAG(endpoint_number) OVER (ORDER BY endpoint_value), 0))
             / 500, 2) AS fraction
FROM user_tab_histograms
WHERE table_name = 'PERF_ORDERS' AND column_name = 'PRIORITY'
ORDER BY priority;

-- show: histogram_type
SELECT column_name, histogram, num_buckets FROM user_tab_col_statistics
WHERE table_name = 'PERF_ORDERS' ORDER BY column_name;

EXPLAIN PLAN FOR SELECT * FROM perf_orders WHERE priority = 1;
-- show: plan_rare_value
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, NULL, 'BASIC ROWS'));

EXPLAIN PLAN FOR SELECT * FROM perf_orders WHERE priority = 4;
-- show: plan_common_value
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, NULL, 'BASIC ROWS'));

-- Statistics go stale when more than 10% of the rows change (the STALE_PERCENT
-- preference). The change counters are flushed from memory every few minutes; flush now.
UPDATE perf_orders SET amount = amount + 1 WHERE priority = 3;
COMMIT;

BEGIN
    DBMS_STATS.FLUSH_DATABASE_MONITORING_INFO;
END;
/

-- check: stale_after_changes
SELECT stale_stats FROM user_tab_statistics
WHERE table_name = 'PERF_ORDERS' AND object_type = 'TABLE';

-- show: modifications
SELECT inserts, updates, deletes FROM user_tab_modifications WHERE table_name = 'PERF_ORDERS';

BEGIN
    DBMS_STATS.GATHER_TABLE_STATS(USER, 'PERF_ORDERS');
END;
/

-- check: fresh_after_gather
SELECT stale_stats FROM user_tab_statistics
WHERE table_name = 'PERF_ORDERS' AND object_type = 'TABLE';

-- 6. Finding slow queries. Oracle has no slow query log; the shared pool keeps every
--    cursor with its statistics in V$SQL, and AWR (snapshots every hour) and ASH (one sample
--    per second of every active session) keep history. AWR and ASH need the Diagnostics
--    Pack licence on Enterprise Edition; Statspack is the free alternative.
-- show: top_sql
SELECT * FROM (
    SELECT sql_id, executions, ROUND(elapsed_time / 1e6, 3) AS elapsed_s,
           SUBSTR(sql_text, 1, 40) AS sql_start
    FROM v$sql
    WHERE parsing_schema_name = USER AND sql_text LIKE '%perf_orders%'
    ORDER BY elapsed_time DESC
) WHERE ROWNUM <= 5;

-- show: diagnostics_licence
SELECT name, value FROM v$parameter
WHERE name IN ('control_management_pack_access', 'statistics_level') ORDER BY name;

-- show: awr_snapshots
SELECT COUNT(*) AS snapshots FROM dba_hist_snapshot;
