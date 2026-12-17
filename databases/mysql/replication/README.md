# Replication: the binary log, binlog formats, GTIDs, source and replica

Author: Animesh Kumar Dubey

MySQL replication keeps copies of a database on other servers. The **source** records every
committed change in its **binary log**. Each **replica** runs a receiver (I/O) thread that
streams the source's binary log into a local relay log, and applier (SQL) threads that replay
it. Replicas serve read traffic, take backups without loading the source, and stand by for
failover. **GTIDs** (global transaction identifiers, `server_uuid:number`) give every
transaction a cluster-wide name, so a replica can say "I have everything up to here" instead of
tracking file names and byte offsets. A real source/replica pair needs two servers; the lesson
script runs what is safe on the single shared tutorial server, and this README walks through the
two-server setup.

| Script | [`mysql.sql`](mysql.sql) |
|---|---|
| Uses | a small `tickets` table it creates (the shared seed is loaded but not needed) |
| Checked results | [`expected.json`](expected.json): the mysql:8.4 defaults and the unsafe-statement notes; file names, positions and UUIDs are printed with `-- show:` |

## How it works

What the script shows on one server:

1. `SHOW BINARY LOG STATUS` (MySQL 8.2+, replaces `SHOW MASTER STATUS`), `SHOW BINARY LOGS` and
   `SHOW BINLOG EVENTS`: the current file and position, and the events inside a log (format
   description, previous GTIDs, one GTID or anonymous GTID event per transaction, then its changes).
2. The defaults of the `mysql:8.4` image: `log_bin = ON`, `server_id = 1`, `binlog_format = ROW`,
   `binlog_row_image = FULL`, `gtid_mode = OFF`, `sync_binlog = 1`, 30 days of retention
   (`binlog_expire_logs_seconds`), `log_replica_updates = ON`.
3. `SHOW REPLICA STATUS` and `SHOW REPLICAS` return no rows: this server is neither a replica nor
   serving one.
4. Binlog formats. With `STATEMENT`, `UPDATE ... LIMIT 1` and `UUID()` are flagged "unsafe" with
   note 1592, because a replica re-executing the SQL could change a different row or generate a
   different value. With `ROW`, the changed rows themselves are logged and nothing is unsafe.

| `binlog_format` | Logs | Trade-off |
|---|---|---|
| `ROW` (default) | before/after images of changed rows | exact; large for statements that touch many rows (`binlog_row_image = MINIMAL` reduces it) |
| `STATEMENT` | the SQL text | compact; non-deterministic statements can make replicas drift |
| `MIXED` | statements, switching to rows for unsafe ones | a compromise; `binlog_format` itself is deprecated since 8.0.34 |

### GTIDs

With `gtid_mode = ON` every transaction gets `server_uuid:N`. `gtid_executed` is the set a server
has applied (for example `3e11fa47-...:1-1520`). A replica with `SOURCE_AUTO_POSITION = 1` sends
its set to the source, which streams whatever is missing: no file names, no positions, and
failover to another replica just works. Requirements: `enforce_gtid_consistency = ON` on all
servers, which forbids statements that cannot be logged as one transaction (for example
`CREATE TABLE ... SELECT` before 8.0.21 or mixing transactional and non-transactional tables).
On a running server, GTIDs are enabled online in steps: `OFF` -> `OFF_PERMISSIVE` ->
`ON_PERMISSIVE` -> `ON`.

## Setting up a source and a replica

A two-server playground (separate from the tutorial's `docker-compose.yml`, on ports 3307 and 3308).
These steps were run end to end against `mysql:8.4` while writing the lesson:

```yaml
# replication-compose.yml
services:
  mysql-source:
    image: mysql:8.4
    environment: {MYSQL_ROOT_PASSWORD: tutorial}
    command: ["--server-id=1", "--gtid-mode=ON", "--enforce-gtid-consistency=ON"]
    ports: ["3307:3306"]
  mysql-replica:
    image: mysql:8.4
    environment: {MYSQL_ROOT_PASSWORD: tutorial}
    command: ["--server-id=2", "--gtid-mode=ON", "--enforce-gtid-consistency=ON", "--relay-log=relay-bin"]
    ports: ["3308:3306"]
    depends_on: [mysql-source]
```

```bash
docker compose -f replication-compose.yml up -d
```

On the **source** (`mysql -h 127.0.0.1 -P 3307 -u root -ptutorial`), create the account replicas
log in with:

```sql
CREATE USER 'repl'@'%' IDENTIFIED BY 'Repl_Pass1';
GRANT REPLICATION SLAVE ON *.* TO 'repl'@'%';   -- the privilege kept its old name in 8.4
```

On the **replica** (`mysql -h 127.0.0.1 -P 3308 -u root -ptutorial`):

```sql
CHANGE REPLICATION SOURCE TO
    SOURCE_HOST = 'mysql-source',        -- the compose service name
    SOURCE_PORT = 3306,
    SOURCE_USER = 'repl',
    SOURCE_PASSWORD = 'Repl_Pass1',
    SOURCE_AUTO_POSITION = 1,            -- GTID-based positioning
    GET_SOURCE_PUBLIC_KEY = 1;           -- caching_sha2_password without TLS needs the RSA key
START REPLICA;
SET PERSIST super_read_only = ON;        -- no writes except from replication (also sets read_only)
SHOW REPLICA STATUS\G
```

`super_read_only` is switched on here rather than in `command:` because the image's first-start
initialization (creating the root account) has to write, and fails on a read-only server.
`SET PERSIST` keeps the setting across restarts.

Healthy output has `Replica_IO_Running: Yes`, `Replica_SQL_Running: Yes`, an empty `Last_Error`
and a small `Seconds_Behind_Source`. Create a database and a table on the source and they appear on
the replica; try writing on the replica and `super_read_only` refuses. `STOP REPLICA` pauses both
threads, `RESET REPLICA ALL` forgets the source.

- Both servers here start empty, so no initial copy is needed. For a source that already has data,
  seed the replica first: the clone plugin (`CLONE INSTANCE FROM 'user'@'source':3306 IDENTIFIED BY ...`),
  MySQL Shell's dump and load utilities, or `mysqldump --single-transaction --source-data`
  (with GTIDs, `--set-gtid-purged=ON`).
- Without GTIDs, use `SOURCE_LOG_FILE` and `SOURCE_LOG_POS` from `SHOW BINARY LOG STATUS` instead of
  `SOURCE_AUTO_POSITION`.
- Replication is asynchronous by default: a source can acknowledge a commit that no replica has yet.
  Semisynchronous replication (`rpl_semi_sync_source` and `rpl_semi_sync_replica` plugins) waits for
  at least one replica to receive it; Group Replication / InnoDB Cluster adds consensus and automatic
  failover.

## Comparison with the other databases

| | MySQL 8.4 | PostgreSQL | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| Change log shipped | binary log (logical: rows or statements) | WAL (physical) or logical decoding | redo log | transaction log |
| Physical standby | (clone plugin for the copy) | streaming replication | Data Guard (physical standby) | Always On availability groups, log shipping |
| Logical / row replication | the normal mode | logical replication (publications, subscriptions) | GoldenGate, Data Guard logical standby | transactional replication |
| Global transaction ids | GTIDs | LSNs | SCNs | LSNs |
| Read-only replicas | `super_read_only` | hot standby | Active Data Guard (licensed option) | readable secondaries |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=mysql/replication DB=mysql
make check LESSON=mysql/replication
```

The script only reads replication state and changes the session's own `binlog_format`; it never
changes global settings of the shared server.

## When to use it

- Read scaling: send reports and read-heavy queries to replicas (accepting slightly stale reads).
- High availability: a replica ready to be promoted when the source fails (automated by InnoDB
  Cluster, Orchestrator or a managed service).
- Backups and analytics on a replica, so the source is not loaded.
- Not a backup on its own: a `DROP TABLE` on the source is replicated within milliseconds. A delayed
  replica (`SOURCE_DELAY = 3600`) or point-in-time recovery from binary logs covers that.

## Common mistakes

- Two servers with the same `server_id` (or the same `server_uuid`, after copying a data directory):
  the replica refuses to connect, or two replicas keep disconnecting each other.
- Writing to a replica: the data diverges and later replicated changes fail. Set `super_read_only`.
- Reading your own write from a replica immediately after committing it on the source.
- Using `binlog_format = STATEMENT` with non-deterministic statements.
- Letting binary logs expire before a lagging or stopped replica has read them.
- Tables without a primary key under row-based replication: each replicated row change can mean a
  full table scan on the replica.
