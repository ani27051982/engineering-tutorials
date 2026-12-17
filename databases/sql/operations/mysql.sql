-- Operations: backup and restore, replication status, statistics and tuning (MySQL 8.4)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/operations DB=mysql   (from databases/)
-- By hand: mysql db < ../seed/mysql.sql; mysql db < mysql.sql
--
-- Real backups (mysqldump, MySQL Shell dump utilities, MySQL Enterprise Backup, the clone
-- plugin) are run outside SQL: see README.md for the commands. This script runs the parts
-- that are SQL: a table-level safety copy, the variables and statements that show binary log
-- and replication state, and the statistics the optimizer uses. Anything that differs from
-- server to server is under "-- show:", not checked.

-- 1. A table to work on: 500 orders with a skewed priority column
--    (priority 1: 50 rows, 2: 75 rows, 3: 125 rows, 4: 250 rows).
CREATE TABLE perf_orders (
    order_id    INT           PRIMARY KEY,
    customer_id INT           NOT NULL,
    priority    INT           NOT NULL,
    amount      DECIMAL(10,2) NOT NULL,
    created_on  DATE          NOT NULL
);

INSERT INTO perf_orders (order_id, customer_id, priority, amount, created_on)
WITH RECURSIVE g (n) AS (
    SELECT 1 UNION ALL SELECT n + 1 FROM g WHERE n < 500
)
SELECT n,
       MOD(n, 50) + 1,
       CASE WHEN n <= 50 THEN 1 WHEN n <= 125 THEN 2 WHEN n <= 250 THEN 3 ELSE 4 END,
       MOD(n * 37, 1000) + 0.50,
       DATE '2025-01-01' + INTERVAL MOD(n, 365) DAY
FROM g;

CREATE INDEX ix_perf_priority ON perf_orders (priority);

-- 2. A safety copy before a risky change. Not a backup (it lives on the same server and
--    dies with it), but the cheapest undo for one table, and a model of the backup rule:
--    a copy is only useful if you have checked it and know how to put it back.
--    CREATE TABLE ... LIKE copies the definition with its indexes; then copy the rows.
CREATE TABLE perf_orders_copy LIKE perf_orders;
INSERT INTO perf_orders_copy SELECT * FROM perf_orders;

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

-- 3. Backup and replication state, from SQL.
--    The binary log records every change; it feeds replication and point-in-time recovery
--    (restore the last dump, then replay the binlog with mysqlbinlog). GTIDs give every
--    transaction a global id so a replica knows exactly what it has applied.
-- show: binlog_settings
SELECT @@log_bin AS log_bin, @@binlog_format AS binlog_format, @@gtid_mode AS gtid_mode,
       @@enforce_gtid_consistency AS enforce_gtid_consistency, @@server_id AS server_id,
       @@binlog_expire_logs_seconds AS binlog_expire_logs_seconds;

-- 8.4 name for the old SHOW MASTER STATUS: the current binlog file and position.
-- show: binlog_position
SHOW BINARY LOG STATUS;

-- show: binlog_files
SHOW BINARY LOGS;

-- On a replica: SHOW REPLICA STATUS (empty on a server that is not a replica). The same
-- data in tables, which can be filtered:
-- show: replication_status
SELECT channel_name, service_state, last_error_message
FROM performance_schema.replication_connection_status;

-- show: replication_applier
SELECT channel_name, service_state FROM performance_schema.replication_applier_status;

-- 4. Statistics. InnoDB keeps persistent statistics (innodb_stats_persistent = ON) and
--    recalculates them after about 10% of the rows change; ANALYZE TABLE does it now.
ANALYZE TABLE perf_orders;

-- n_rows is the optimizer's row count (sampled from innodb_stats_persistent_sample_pages
-- leaf pages, 20 by default; 500 rows fit, so it is exact here).
-- check: stats_row_estimate
SELECT n_rows AS estimated_rows
FROM mysql.innodb_table_stats
WHERE database_name = DATABASE() AND table_name = 'perf_orders';

-- n_diff_pfx01 is the number of distinct values in the first index column.
-- check: stats_distinct_priorities
SELECT stat_value AS distinct_values
FROM mysql.innodb_index_stats
WHERE database_name = DATABASE() AND table_name = 'perf_orders'
  AND index_name = 'ix_perf_priority' AND stat_name = 'n_diff_pfx01';

-- Index statistics give counts only. A histogram (8.0+) gives the distribution, also for
-- columns without an index. A singleton histogram stores [value, cumulative fraction].
ANALYZE TABLE perf_orders UPDATE HISTOGRAM ON priority WITH 16 BUCKETS;

-- JSON_TABLE cannot read the data dictionary view directly ("Incorrect arguments to
-- JSON_TABLE"), so copy the histogram into a variable first.
SELECT histogram INTO @priority_histogram
FROM information_schema.column_statistics
WHERE schema_name = DATABASE() AND table_name = 'perf_orders' AND column_name = 'priority';

-- check: stats_histogram
SELECT b.priority,
       ROUND(b.cumulative - COALESCE(LAG(b.cumulative) OVER (ORDER BY b.priority), 0), 2) AS fraction
FROM JSON_TABLE(@priority_histogram, '$.buckets[*]'
                COLUMNS (priority   INT    PATH '$[0]',
                         cumulative DOUBLE PATH '$[1]')) AS b
ORDER BY b.priority;

-- show: histogram_type
SELECT histogram->>'$."histogram-type"' AS histogram_type,
       histogram->>'$."number-of-buckets-specified"' AS buckets_asked
FROM information_schema.column_statistics
WHERE schema_name = DATABASE() AND table_name = 'perf_orders' AND column_name = 'priority';

-- show: plan_rare_value
EXPLAIN FORMAT=TREE SELECT * FROM perf_orders WHERE priority = 1;

-- show: plan_common_value
EXPLAIN FORMAT=TREE SELECT * FROM perf_orders WHERE priority = 4;

-- 5. Finding slow queries.
--    The slow query log writes statements slower than long_query_time seconds to a file
--    (SET GLOBAL slow_query_log = ON; needs SYSTEM_VARIABLES_ADMIN). Read it with
--    mysqldumpslow or pt-query-digest.
-- show: slow_log_settings
SELECT @@slow_query_log AS slow_query_log, @@long_query_time AS long_query_time,
       @@log_queries_not_using_indexes AS log_queries_not_using_indexes,
       @@performance_schema AS performance_schema;

-- Performance Schema groups statements by digest (normalized text), like PostgreSQL's
-- pg_stat_statements, and is on by default. The sys schema has friendlier views
-- (sys.statements_with_full_table_scans, sys.schema_unused_indexes, ...).
-- show: top_statements
SELECT LEFT(digest_text, 50) AS statement, count_star AS calls,
       ROUND(sum_timer_wait / 1e12, 4) AS total_seconds, sum_rows_examined AS rows_examined
FROM performance_schema.events_statements_summary_by_digest
WHERE schema_name = DATABASE()
ORDER BY sum_timer_wait DESC
LIMIT 5;

-- show: unused_indexes
SELECT object_name, index_name FROM sys.schema_unused_indexes
WHERE object_schema = DATABASE() ORDER BY object_name, index_name;
