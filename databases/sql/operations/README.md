# Operations: backup and restore, replication, statistics and performance tuning

Author: Animesh Kumar Dubey

Writing SQL is half of running a database; the other half is keeping it safe and fast.
That means **backups you have actually restored**, **replication** so a second server can take
over, and **statistics and monitoring** so the optimizer picks good plans and you can find the
slow queries. Most backup tools are programs, not SQL, so this lesson gives their commands
below and runs, on all four databases, the parts that are SQL: a table-level safety copy and
restore, a real SQL Server backup and an Oracle Data Pump export, the views that show backup and
replication state, and gathering and reading optimizer statistics.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../seed`](../seed) plus a generated `perf_orders` table (500 rows, priority 1 to 4 with 10%, 15%, 25%, 50% of the rows) |
| Checked results | [`expected.json`](expected.json), identical on all four databases, plus [`expected.oracle.json`](expected.oracle.json) and [`expected.sqlserver.json`](expected.sqlserver.json) for steps only those two run |

## How it works

1. **Safety copy and restore** (all four, checked): copy `perf_orders`, run a `DELETE` with the
   wrong `WHERE` (250 rows gone), and put back only the missing rows from the copy. The checks
   compare row counts and the sum of `amount` before, after the accident and after the restore.
   This is not a backup (it lives on the same server), but it is the pattern every restore
   follows: take the copy, **verify it**, know how to put it back.
2. **Backup from SQL**: SQL Server runs `BACKUP DATABASE ... WITH COPY_ONLY, CHECKSUM` to a file
   in the container and `RESTORE VERIFYONLY`, then reads the history in `msdb` (checked). Oracle
   starts a Data Pump export of one table with `DBMS_DATAPUMP` (checked: `COMPLETED`).
   PostgreSQL and MySQL show the settings that backups and point-in-time recovery depend on.
3. **Replication state** (all `-- show:`, since it depends on the server): which role the
   server has and which replicas or slots it feeds.
4. **Statistics** (checked): gather them, then read what the optimizer now believes: 500 rows,
   4 distinct priorities, and the frequency of each priority (0.1, 0.15, 0.25, 0.5). The two
   `EXPLAIN` outputs show the estimate for a rare and a common value.
5. **Staleness**: Oracle reports `STALE_STATS = YES` after 25% of the rows change and `NO` after
   gathering again; SQL Server's `modification_counter` counts 125 changed rows, then 0.
6. **Slow query tools** (`-- show:`): slow logs, statement statistics, plan cache, sessions.

## Backup and restore commands

Run these from a shell. With the lab containers, prefix them with
`docker compose exec <service>` (`postgresql`, `mysql`, `oracle`, `sqlserver`) and copy files out
with `docker compose cp`. Two tools are missing from these small images: `mysqlbinlog` (it comes with
the MySQL client tools) and Oracle's `rman`.

### PostgreSQL

```bash
# Logical: one database in the compressed custom format, restore in parallel.
pg_dump -h localhost -U tutorial -d tutorial -Fc -f tutorial.dump
pg_restore -h localhost -U tutorial -d tutorial_copy -j 4 tutorial.dump
pg_dump -d tutorial -n t_sql_ranking -f ranking.sql        # one schema, plain SQL
pg_dumpall --globals-only -f globals.sql                     # roles and tablespaces (not in pg_dump)

# Physical: a copy of the whole cluster plus the WAL needed to make it consistent.
pg_basebackup -h localhost -U tutorial -D /backup/base -X stream -P
# (Add -Ft -z for compressed tar files. pg_combinebackup cannot read those until you unpack them.)
# PostgreSQL 17: incremental backups (set summarize_wal = on before the base backup), merged with
# pg_combinebackup.
pg_basebackup -h localhost -U tutorial -D /backup/incr1 --incremental=/backup/base/backup_manifest
pg_combinebackup /backup/base /backup/incr1 -o /backup/full
```

Point-in-time recovery: archive every WAL file (`archive_mode = on` plus `archive_command`),
restore a base backup, set `restore_command` and `recovery_target_time` in
`postgresql.conf`, create an empty `recovery.signal` file and start the server. `pg_dump`
cannot be run from SQL: it is a client program that connects like any other session.

### MySQL

```bash
# Logical: a consistent InnoDB snapshot without locking, with routines, triggers and events,
# and the binlog position recorded as a comment (for point-in-time recovery or a new replica).
mysqldump -h 127.0.0.1 -u root -p --single-transaction --routines --triggers --events \
          --source-data=2 --databases shop > shop.sql
mysql -h 127.0.0.1 -u root -p < shop.sql

# MySQL Shell: parallel, chunked dumps, much faster for large data.
mysqlsh root@127.0.0.1 -- util dump-instance /backup/full --threads=4
mysqlsh root@127.0.0.1 -- util dump-schemas shop --outputUrl=/backup/shop
mysqlsh root@127.0.0.1 -- util load-dump /backup/shop

# Point-in-time recovery: restore the dump, then replay the binlog from the position the dump
# recorded (its CHANGE REPLICATION SOURCE comment) up to just before the mistake. Without
# --start-position, changes that are already in the dump run a second time.
grep -m1 "SOURCE_LOG_POS" shop.sql     # for example SOURCE_LOG_FILE='binlog.000002', SOURCE_LOG_POS=839
mysqlbinlog --database=shop --start-position=839 --stop-datetime="2025-06-01 10:59:00" \
            binlog.000002 binlog.000003 | mysql -u root -p
# Name every binlog file up to the mistake: --start-position counts only for the first one.
# --database=shop matters because the binlog holds the changes of every database on the server and
# only shop was restored; without it the other databases get their changes a second time. DDL such as
# ALTER TABLE is logged as a statement and passes this filter only if it ran after USE shop.
```

`mysqlpump` was deprecated in 8.0.34 and is removed in 8.4: use MySQL Shell. Physical backups
come from MySQL Enterprise Backup (commercial), Percona XtraBackup (open source) or the clone
plugin (`INSTALL PLUGIN clone SONAME 'mysql_clone.so'; CLONE LOCAL DATA DIRECTORY = '/backup/clone';`).

### Oracle

```bash
# RMAN: physical backups, the standard. Online backups need ARCHIVELOG mode.
rman target /
RMAN> BACKUP DATABASE PLUS ARCHIVELOG;
RMAN> LIST BACKUP SUMMARY;
RMAN> RESTORE DATABASE;          # after STARTUP MOUNT
RMAN> RECOVER DATABASE;          # apply archived and online redo
RMAN> ALTER DATABASE OPEN;

# Data Pump: logical export and import of schemas or tables (files land in a directory object).
expdp system/pw@//localhost:1521/FREEPDB1 schemas=SHOP directory=DATA_PUMP_DIR dumpfile=shop.dmp logfile=shop_exp.log
impdp system/pw@//localhost:1521/FREEPDB1 directory=DATA_PUMP_DIR dumpfile=shop.dmp remap_schema=SHOP:SHOP_COPY
```

Oracle can also undo mistakes without a restore: Flashback Query (`SELECT ... AS OF TIMESTAMP`)
reads old rows from undo, `FLASHBACK TABLE t TO TIMESTAMP ...` rewinds a table (needs
`ENABLE ROW MOVEMENT`), and `FLASHBACK TABLE t TO BEFORE DROP` brings a dropped table back from
the recycle bin. The script runs the Data Pump export from PL/SQL with `DBMS_DATAPUMP`.

### SQL Server

```sql
BACKUP DATABASE shop TO DISK = '/var/opt/mssql/backup/shop_full.bak' WITH COMPRESSION, CHECKSUM, INIT;
BACKUP DATABASE shop TO DISK = '/var/opt/mssql/backup/shop_diff.bak' WITH DIFFERENTIAL, CHECKSUM;
BACKUP LOG shop TO DISK = '/var/opt/mssql/backup/shop_log1.trn' WITH CHECKSUM;   -- FULL recovery model only

-- Restore under a new name; MOVE gives the data and log files new paths.
RESTORE FILELISTONLY FROM DISK = '/var/opt/mssql/backup/shop_full.bak';
RESTORE DATABASE shop_copy FROM DISK = '/var/opt/mssql/backup/shop_full.bak'
    WITH MOVE 'shop' TO '/var/opt/mssql/data/shop_copy.mdf',
         MOVE 'shop_log' TO '/var/opt/mssql/data/shop_copy_log.ldf', NORECOVERY;
RESTORE LOG shop_copy FROM DISK = '/var/opt/mssql/backup/shop_log1.trn'
    WITH STOPAT = '2025-06-01T10:59:00', RECOVERY;
```

SQL Server 2022 can also back up to S3-compatible object storage (`BACKUP ... TO URL`). The
lesson writes `t_sql_operations_lesson.bak` into `/var/opt/mssql/data` of the container and
overwrites it on every run (`INIT`); it uses `COPY_ONLY` so it does not disturb a real backup
chain.

## Syntax side by side

| | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|
| Logical backup | `pg_dump`, `pg_dumpall` | `mysqldump`, MySQL Shell `util.dumpInstance` | Data Pump `expdp` / `DBMS_DATAPUMP` | (none built in; `bcp` per table, BACPAC) |
| Physical backup | `pg_basebackup` (17: incremental) | Enterprise Backup, XtraBackup, clone plugin | RMAN | `BACKUP DATABASE` / `BACKUP LOG` |
| Point in time | WAL archive + `recovery_target_time` | dump + `mysqlbinlog` replay | ARCHIVELOG + RMAN `RECOVER ... UNTIL TIME` | log backups + `RESTORE LOG ... WITH STOPAT` |
| Verify a backup | restore it (`pg_verifybackup` checks a base backup) | restore it | `RESTORE DATABASE VALIDATE` in RMAN | `RESTORE VERIFYONLY`, best: restore it |
| Gather statistics | `ANALYZE t` (autovacuum does it too) | `ANALYZE TABLE t`, `... UPDATE HISTOGRAM ON c` | `DBMS_STATS.GATHER_TABLE_STATS` | `UPDATE STATISTICS t WITH FULLSCAN` |
| Read statistics | `pg_class.reltuples`, `pg_stats` | `mysql.innodb_table_stats`, `innodb_index_stats`, `information_schema.column_statistics` | `USER_TABLES.NUM_ROWS`, `USER_TAB_COL_STATISTICS`, `USER_TAB_HISTOGRAMS` | `sys.dm_db_stats_properties`, `sys.dm_db_stats_histogram`, `DBCC SHOW_STATISTICS` |
| Stale statistics | `pg_stat_user_tables.n_mod_since_analyze` | changed rows are tracked internally (10% triggers a recalculation) | `USER_TAB_STATISTICS.STALE_STATS` | `modification_counter` |
| Slow query log | `log_min_duration_statement` | `slow_query_log`, `long_query_time` | none: V$SQL, AWR, ASH | none: Query Store, Extended Events |
| Statement statistics | `pg_stat_statements` (extension) | Performance Schema digests, `sys` schema | `V$SQL`, AWR (`DBA_HIST_*`) | `sys.dm_exec_query_stats`, Query Store |
| What runs now | `pg_stat_activity` | `performance_schema.processlist`, `SHOW PROCESSLIST` | `V$SESSION`, `V$ACTIVE_SESSION_HISTORY` | `sys.dm_exec_requests`, `sys.dm_exec_sessions` |

## Replication overview

| | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|
| Physical copy of the whole server | streaming replication (WAL), hot standby for reads | (none built in: replicas apply the binlog; the clone plugin copies a server to start one) | Data Guard physical standby (Active Data Guard for reads, extra licence) | Always On availability groups, log shipping |
| Logical / row-based | logical replication: `CREATE PUBLICATION` / `CREATE SUBSCRIPTION` | binlog replication, with GTIDs (`gtid_mode = ON`), Group Replication / InnoDB Cluster | GoldenGate (separate product), Data Guard logical standby | transactional and merge replication |
| Sync options | `synchronous_standby_names` | semi-synchronous plugin, Group Replication | `SYNC` / `ASYNC` redo transport, protection modes | synchronous or asynchronous commit per replica |
| Status from SQL | `pg_stat_replication`, `pg_replication_slots`, `pg_is_in_recovery()` | `SHOW REPLICA STATUS`, `SHOW BINARY LOG STATUS`, `performance_schema.replication_*` | `V$DATABASE.DATABASE_ROLE`, `V$ARCHIVE_DEST`, `V$DATAGUARD_STATS` | `sys.dm_hadr_database_replica_states`, `SERVERPROPERTY('IsHadrEnabled')` |

Replication is not a backup: a `DELETE` with the wrong `WHERE` is copied to every replica in
milliseconds. Keep both.

## Performance tuning checklist

1. **Find the slow statements first** with the statement statistics above (total time, not
   just the single slowest call). Do not tune by guessing.
2. **Read the plan** (`EXPLAIN`, `EXPLAIN ANALYZE`, `EXPLAIN FORMAT=TREE` / `EXPLAIN ANALYZE`,
   `DBMS_XPLAN`, `SET SHOWPLAN_*` or actual execution plans) and compare **estimated rows with
   actual rows**. A big gap means the statistics are stale or the predicate is hard to estimate.
3. **Keep statistics fresh**: after bulk loads and big deletes gather them yourself; check that the
   automatic jobs run (autovacuum, InnoDB auto recalculation, Oracle's maintenance window, SQL
   Server `AUTO_UPDATE_STATISTICS`). Add histograms for skewed columns (this lesson's `priority`).
4. **Index for the filters and joins** the slow statements use; remove indexes that are never
   used (`pg_stat_user_indexes`, `sys.schema_unused_indexes`, `sys.dm_db_index_usage_stats`,
   `V$OBJECT_USAGE` with index monitoring). See the [indexes](../indexes) lesson.
5. **Check waits**, not just CPU: locks, I/O, log flushes (`pg_stat_activity.wait_event`,
   Performance Schema waits, ASH, `sys.dm_os_wait_stats`).
6. **Memory and configuration** last: `shared_buffers` / `work_mem`, `innodb_buffer_pool_size`,
   SGA/PGA targets, `max server memory`.

Oracle licensing note: AWR, ASH and the `DBA_HIST_*` views are part of the Diagnostics Pack, a
paid option on Enterprise Edition. Use Statspack if you do not have it.

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/operations DB=postgresql      # or mysql, oracle, sqlserver
make check LESSON=sql/operations                  # compare all four with the expected files
```

The Oracle run takes about 20 seconds because of the Data Pump job. The SQL Server script
needs permission to back up (`sysadmin` or `db_backupoperator`) and to read `msdb`.

The overrides: [`expected.oracle.json`](expected.oracle.json) adds `datapump_export`,
`stale_after_changes` and `fresh_after_gather`; [`expected.sqlserver.json`](expected.sqlserver.json)
adds `last_backup`, `modifications_since_update` and `modifications_after_stats_update`. The other
two databases have no equivalent that runs from SQL with a fixed result.

## When to use it

- Write down how long you may lose data for (RPO) and how long a restore may take (RTO), then
  pick the tools: nightly logical dumps are fine for small databases; physical backups with
  continuous log archiving give minutes of RPO for large ones.
- Test a restore on a schedule, into a separate server, and time it.
- Use replication for availability and read scaling, backups for mistakes and disasters.
- Gather statistics after every large data change, and look at statement statistics weekly.

## Common mistakes

- Never restoring a backup until the day it is needed, and finding it unreadable or incomplete.
- Keeping backups on the same disk or server as the database.
- PostgreSQL: `pg_dump` per database without `pg_dumpall --globals-only`, so roles are lost.
- MySQL: `mysqldump` without `--single-transaction` (inconsistent or locking dump) or without
  `--routines --events`; scripts that still call `mysqlpump`, which 8.4 no longer ships.
- Oracle: running in `NOARCHIVELOG` (like this lab container) in production, which allows only
  cold backups and no point-in-time recovery.
- SQL Server: FULL recovery model without log backups, so the log file grows until the disk is full;
  an ad hoc full backup without `COPY_ONLY` that resets the differential base.
- Forgotten replication slots (PostgreSQL) or stopped replicas that make the primary keep WAL or
  binlogs until the disk fills.
- Comparing plans or timings between servers instead of estimated versus actual rows.
