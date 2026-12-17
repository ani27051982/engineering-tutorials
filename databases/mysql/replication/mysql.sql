-- MySQL replication building blocks on a single server: the binary log, binlog formats,
-- GTIDs and the replica status views
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=mysql/replication DB=mysql   (from databases/)
-- By hand: mysql -u root -p lesson_db < ../../sql/seed/mysql.sql, then the same with mysql.sql.
--
-- Replication copies every committed change from a source server to one or more replicas.
-- The source writes changes to its binary log; each replica's I/O (receiver) thread copies
-- the log into a local relay log and its SQL (applier) threads replay it. A real source and
-- replica need two servers, so the full setup (docker-compose, CHANGE REPLICATION SOURCE TO,
-- START REPLICA) is in the README. What can run safely on the one shared tutorial server is
-- here: inspecting the binary log, the GTID settings, the binlog formats and the empty
-- replica status. Positions, file names and UUIDs differ per server, so they are printed
-- (-- show:); only defaults of the mysql:8.4 image and statement behaviour are checked.

-- 1. The binary log is on by default since MySQL 8.0. SHOW BINARY LOG STATUS (8.2+, it
--    replaces SHOW MASTER STATUS) gives the current file and position, and the GTID set
--    executed so far: the coordinates a replica starts from.
-- show: binary_log_status
SHOW BINARY LOG STATUS;

-- show: binary_logs
SHOW BINARY LOGS;

-- The first events of the oldest binary log file: a format description, the previous GTID
-- set, then one GTID (or anonymous GTID) event per transaction followed by its changes.
-- show: binlog_events
SHOW BINLOG EVENTS LIMIT 6;

-- 2. The server settings replication depends on.
-- show: replication_variables
SHOW VARIABLES WHERE Variable_name IN ('log_bin', 'log_bin_basename', 'server_id', 'server_uuid',
    'gtid_mode', 'enforce_gtid_consistency', 'binlog_format', 'binlog_row_image', 'sync_binlog',
    'binlog_expire_logs_seconds', 'log_replica_updates', 'replica_parallel_workers',
    'replica_preserve_commit_order', 'read_only', 'super_read_only');

-- show: gtid_mode
SHOW VARIABLES LIKE 'gtid_mode';

-- show: binlog_format
SHOW VARIABLES LIKE 'binlog_format';

-- Defaults of the mysql:8.4 image, checked: binary log on, server_id 1, row-based logging
-- of full row images, GTIDs off, a sync of the binary log at every commit (crash safe),
-- 30 days of retention, and replicas that log what they apply (needed to chain replicas).
-- check: replication_defaults
SELECT @@log_bin                   AS log_bin,
       @@server_id                 AS server_id,
       @@binlog_format             AS binlog_format,
       @@binlog_row_image          AS binlog_row_image,
       @@gtid_mode                 AS gtid_mode,
       @@enforce_gtid_consistency  AS enforce_gtid_consistency,
       @@sync_binlog               AS sync_binlog,
       @@binlog_expire_logs_seconds / 86400 AS retention_days,
       @@log_replica_updates       AS log_replica_updates;

-- With gtid_mode OFF, transactions get anonymous GTIDs and the executed set stays empty.
-- check: gtid_executed_empty
SELECT @@global.gtid_executed = '' AS no_gtids_yet, @@gtid_next AS gtid_next;

-- server_uuid is the first half of every GTID this server generates ("uuid:transaction_no").
-- show: server_uuid
SELECT @@server_uuid AS server_uuid;

-- 3. This server is a source with no replicas, and not a replica itself: both status
--    commands return no rows, and the performance_schema replication tables are empty.
-- check: replica_status
SHOW REPLICA STATUS;

-- check: replicas_connected
SHOW REPLICAS;

-- check: replication_tables
SELECT (SELECT COUNT(*) FROM performance_schema.replication_connection_configuration) AS channels,
       (SELECT COUNT(*) FROM performance_schema.replication_applier_status)           AS appliers,
       @@read_only AS read_only, @@super_read_only AS super_read_only;

-- 4. Binlog formats. ROW (the default) logs the changed rows themselves, so the replica
--    applies exactly what happened. STATEMENT logs the SQL text, which the replica
--    re-executes: a statement whose result can differ there is "unsafe". MySQL notices
--    and adds note 1592. (binlog_format is deprecated since 8.0.34 because ROW is the
--    future; setting it raises warning 1287, but it still works in 8.4.)
CREATE TABLE tickets (id INT PRIMARY KEY, holder VARCHAR(40), token VARCHAR(36));
INSERT INTO tickets (id, holder) VALUES (1, 'Asha'), (2, 'Ravi'), (3, 'Mia');

SET SESSION binlog_format = 'STATEMENT';

-- Which row does LIMIT 1 pick without ORDER BY? The replica might pick another one.
UPDATE tickets SET holder = 'Lucky winner' LIMIT 1;

-- check: unsafe_limit
SHOW WARNINGS;

-- UUID() returns a new value on the replica.
UPDATE tickets SET token = UUID() WHERE id = 2;

-- check: unsafe_uuid
SHOW WARNINGS;

-- ORDER BY on the primary key makes this LIMIT deterministic, yet MySQL still flags every
-- UPDATE/DELETE ... LIMIT in statement format: it does not try to prove the order is total.
UPDATE tickets SET holder = 'Asha' ORDER BY id LIMIT 1;

-- check: limit_flagged_even_with_order_by
SHOW WARNINGS;

-- With ROW format nothing is unsafe: the changed rows are logged, not the statement.
SET SESSION binlog_format = 'ROW';
UPDATE tickets SET holder = 'Lucky winner' LIMIT 1;

-- check: row_format_no_warning
SHOW WARNINGS;

-- 5. Statements that are never written to the binary log for this session: with
--    sql_log_bin = 0 (needs SYSTEM_VARIABLES_ADMIN), changes stay on this server only. Used
--    for local maintenance on a replica; dangerous on a source, because the replicas then
--    silently differ. Shown here as a value only, not changed.
-- check: sql_log_bin
SELECT @@session.sql_log_bin AS sql_log_bin;
