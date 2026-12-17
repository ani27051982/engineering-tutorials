-- Operations: backup and restore, replication status, statistics and tuning (PostgreSQL 17)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/operations DB=postgresql   (from databases/)
-- By hand: psql -f ../seed/postgresql.sql -f postgresql.sql in an empty schema.
--
-- Real backups (pg_dump, pg_basebackup) are separate programs, not SQL: see README.md for
-- the commands. This script runs the parts that are SQL: a table-level safety copy, the
-- settings and views that show backup and replication state, and the statistics the
-- planner uses. Anything that differs from server to server is under "-- show:", not checked.

-- 1. A table to work on: 500 orders with a skewed priority column
--    (priority 1: 50 rows, 2: 75 rows, 3: 125 rows, 4: 250 rows).
CREATE TABLE perf_orders (
    order_id    INTEGER       PRIMARY KEY,
    customer_id INTEGER       NOT NULL,
    priority    INTEGER       NOT NULL,
    amount      NUMERIC(10,2) NOT NULL,
    created_on  DATE          NOT NULL
);

INSERT INTO perf_orders (order_id, customer_id, priority, amount, created_on)
SELECT n,
       MOD(n, 50) + 1,
       CASE WHEN n <= 50 THEN 1 WHEN n <= 125 THEN 2 WHEN n <= 250 THEN 3 ELSE 4 END,
       MOD(n * 37, 1000) + 0.50,
       DATE '2025-01-01' + MOD(n, 365)
FROM generate_series(1, 500) AS g(n);

CREATE INDEX ix_perf_priority ON perf_orders (priority);

-- 2. A safety copy before a risky change. Not a backup (it lives in the same database and
--    dies with it), but the cheapest undo for one table, and a model of the backup rule:
--    a copy is only useful if you have checked it and know how to put it back.
CREATE TABLE perf_orders_copy AS SELECT * FROM perf_orders;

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
       COUNT(*) FILTER (WHERE priority = 4) AS priority_4_rows
FROM perf_orders;

DROP TABLE perf_orders_copy;

-- 3. Backup and replication state, from SQL.
--    wal_level must be replica (or logical) for pg_basebackup and streaming replication;
--    archive_mode + archive_command (or archive_library) are what point-in-time recovery needs.
-- show: wal_settings
SELECT name, setting FROM pg_settings
WHERE name IN ('wal_level', 'archive_mode', 'archive_command', 'max_wal_senders',
               'max_replication_slots', 'hot_standby', 'synchronous_standby_names')
ORDER BY name;

-- Am I a primary or a standby?
-- show: is_standby
SELECT pg_is_in_recovery() AS is_standby;

-- On a primary: one row per connected standby or pg_basebackup, with how far behind it is.
-- show: replication_status
SELECT application_name, state, sync_state,
       pg_wal_lsn_diff(pg_current_wal_lsn(), replay_lsn) AS replay_lag_bytes
FROM pg_stat_replication;

-- Slots keep WAL for a consumer that is away; a forgotten slot fills the disk.
-- show: replication_slots
SELECT slot_name, slot_type, active, wal_status FROM pg_replication_slots;

-- Logical replication: publications on the source, subscriptions on the target.
-- show: publications
SELECT pubname, puballtables FROM pg_publication;

-- 4. Statistics: the planner estimates row counts from samples gathered by ANALYZE
--    (autovacuum runs it in the background after enough rows change). After a bulk load
--    or a big delete, run it yourself.
ANALYZE perf_orders;

-- reltuples is the planner's row count. 500 rows fit in the sample, so it is exact here.
-- check: stats_row_estimate
SELECT CAST(reltuples AS INTEGER) AS estimated_rows
FROM pg_class
WHERE relname = 'perf_orders' AND relnamespace = current_schema()::regnamespace;

-- n_distinct > 0 is a count; a negative value means "this fraction of the rows".
-- check: stats_distinct_priorities
SELECT CAST(n_distinct AS INTEGER) AS distinct_values
FROM pg_stats
WHERE schemaname = current_schema() AND tablename = 'perf_orders' AND attname = 'priority';

-- The most common values and their frequencies: how the planner knows priority = 1 is rare
-- (an index scan) and priority = 4 is half the table (a sequential scan).
-- check: stats_histogram
SELECT CAST(v AS INTEGER) AS priority, ROUND(CAST(f AS NUMERIC), 2) AS fraction
FROM pg_stats s
CROSS JOIN LATERAL unnest(CAST(CAST(s.most_common_vals AS TEXT) AS INTEGER[]),
                          s.most_common_freqs) AS m(v, f)
WHERE s.schemaname = current_schema() AND s.tablename = 'perf_orders' AND s.attname = 'priority'
ORDER BY priority;

-- show: plan_rare_value
EXPLAIN SELECT * FROM perf_orders WHERE priority = 1;

-- show: plan_common_value
EXPLAIN SELECT * FROM perf_orders WHERE priority = 4;

-- When statistics were last gathered and how many rows changed since; this is what
-- autovacuum looks at (counters are updated asynchronously, so they vary).
-- show: table_activity
SELECT relname, n_live_tup, n_dead_tup, n_mod_since_analyze, last_analyze, last_autoanalyze
FROM pg_stat_user_tables
WHERE schemaname = current_schema() AND relname = 'perf_orders';

-- 5. Finding slow queries.
--    log_min_duration_statement = 500 logs every statement slower than 500 ms
--    (-1 = off, 0 = everything). A superuser can set it per session to try it out.
-- show: slow_log_setting
SELECT name, setting, unit FROM pg_settings
WHERE name IN ('log_min_duration_statement', 'track_io_timing', 'shared_preload_libraries')
ORDER BY name;

-- pg_stat_statements groups every statement by its normalized text with call counts and
-- times. It must be in shared_preload_libraries (a restart) and then
-- CREATE EXTENSION pg_stat_statements; this lab server does not load it.
-- show: pg_stat_statements_available
SELECT name, default_version, installed_version
FROM pg_available_extensions WHERE name = 'pg_stat_statements';

-- Live view of what every session is doing right now: long runners, waits, idle in transaction.
-- show: active_sessions
SELECT pid, state, wait_event_type, LEFT(query, 40) AS query_start
FROM pg_stat_activity
WHERE datname = current_database() AND pid <> pg_backend_pid() AND state <> 'idle';

-- Indexes that are never used still cost on every write.
-- show: index_usage
SELECT indexrelname, idx_scan FROM pg_stat_user_indexes
WHERE schemaname = current_schema() ORDER BY indexrelname;
