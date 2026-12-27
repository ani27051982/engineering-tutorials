# Persistence and scaling: RDB, AOF, replication, Sentinel, Redis Cluster

Author: Animesh Kumar Dubey

Redis keeps the whole dataset in memory, so "is my data safe?" has two answers. Persistence
decides what survives a restart: periodic **RDB** snapshots, an **AOF** log of every write, or
both. Replication, **Sentinel** and **Redis Cluster** decide what survives the loss of a whole
machine and how the data is spread over several. Most of this cannot be demonstrated on the
single shared server of this repo without changing its configuration, so the lesson reads the
settings, runs one real `BGSAVE`, checks the replication role, and computes Cluster hash slots
in Python (the server has cluster support disabled and refuses `CLUSTER KEYSLOT`). The rest is
explained here with docker-compose sketches you can run on your own machine.

| Script | [`persistence.py`](persistence.py) (Python, redis-py) |
|---|---|
| Keys used | `t:persistence:*` only; the server configuration is only read |
| Tests | `tests/unit/test_redis_persistence.py` (save rules, CRC16, hash slots checked against the Redis docs and redis-py), `tests/integration/test_redis_persistence_integration.py`, golden output `tests/regression/golden/redis-persistence.txt` |

## How it works

### RDB, AOF, or both

| | RDB snapshot | AOF (append-only file) | Both (recommended) |
|---|---|---|---|
| What is written | the whole dataset, in a compact binary file | every write command | AOF whose base file is an RDB snapshot |
| When | `save` rules, `BGSAVE`, shutdown | continuously; fsync per `appendfsync` | |
| Data lost in a crash | everything since the last snapshot (minutes) | about 1 s with `everysec` (default), ~0 with `always` | about 1 s |
| Restart time | fast | slower (replay), fast again with the RDB preamble | fast |
| Settings | `save "3600 1 300 100 60 10000"`, `dbfilename` | `appendonly yes`, `appendfsync`, `appenddirname` | both, `aof-use-rdb-preamble yes` |

- `save "3600 1 300 100 60 10000"` (the default since Redis 7) means: snapshot after 3600 s if
  at least 1 key changed, after 300 s if 100 changed, after 60 s if 10000 changed. `save ""`
  turns automatic snapshots off. `parse_save_rules` decodes the string.
- `BGSAVE` forks a child that writes the snapshot while the parent keeps serving; copy-on-write
  means a busy server can need noticeably more memory during the save. The command returns at
  once, so the lesson waits for `rdb_bgsave_in_progress` to become 0 and checks
  `rdb_last_bgsave_status:ok` instead of sleeping. `BGSAVE SCHEDULE` waits for a running AOF
  rewrite instead of failing. While it waits, `rdb_bgsave_in_progress` is 0 as well, so the
  lesson also checks that `rdb_saves`, which goes up when a snapshot starts, has moved.
  `LASTSAVE` (Unix seconds) only proves that a save finished at or after the moment you asked, because of its one-second resolution.
- Since Redis 7.0 the AOF is a directory (`appendonlydir`) with a base file, incremental files
  and a manifest; `BGREWRITEAOF` compacts it in the background.
- `main()` prints this server's `save`, `appendonly`, `appendfsync`, `aof-use-rdb-preamble`,
  `dir` and `dbfilename` after the demo; they are not part of the golden output because they
  depend on the server.

### Replication

`REPLICAOF host port` (on the replica) makes it copy the master: a full sync (RDB transfer)
first, then a stream of every write. Replication is **asynchronous**: the master answers the
client before the replicas have the write, so a write can be lost if the master dies right
after. `WAIT numreplicas timeout` blocks until that many replicas acknowledged the client's
writes (the demo's `WAIT 0 0` returns 0 at once: there are no replicas), and Redis 7.2 added
`WAITAOF` for fsync acknowledgements. Neither turns Redis into a strongly consistent store.
`INFO replication` shows `role:master` or `role:slave` (the field keeps the old name). The
lesson never runs `REPLICAOF` on the shared server: it would discard its data and turn it into
a read-only copy of another server.

### Sentinel (high availability without sharding)

Sentinel processes watch a master and its replicas. When a quorum of Sentinels agree the master
is down, they elect a leader that promotes a replica and reconfigures the others. Clients do not
hard-code the master: they ask Sentinel (`SENTINEL GET-MASTER-ADDR-BY-NAME mymaster`), which
redis-py does with `redis.sentinel.Sentinel`. Run at least three Sentinels on separate machines.

```yaml
# Sketch: docker compose -f sentinel.yml up   (not run by this repo's tests)
services:
  master:
    image: redis:7.4
  replica:
    image: redis:7.4
    command: redis-server --replicaof master 6379
  sentinel1: &sentinel
    image: redis:7.4
    depends_on: [master, replica]
    entrypoint: ["sh", "-c"]
    command:
      - |
        cat > /tmp/sentinel.conf <<'CONF'
        sentinel resolve-hostnames yes
        sentinel monitor mymaster master 6379 2
        sentinel down-after-milliseconds mymaster 5000
        sentinel failover-timeout mymaster 10000
        CONF
        exec redis-sentinel /tmp/sentinel.conf
  sentinel2: *sentinel
  sentinel3: *sentinel
```

The `2` in `sentinel monitor` is the quorum: two Sentinels must agree the master is down.
Sentinel rewrites its config file, which is why it is generated into a writable path.

### Redis Cluster (sharding plus failover)

The keyspace is split into **16384 hash slots**. A key's slot is `CRC16(key) mod 16384` with the
CRC16-CCITT (XModem) polynomial; the lesson implements it (`crc16`, `key_slot`) and checks it
against the standard check value (`"123456789"` -> `0x31C3`), the values in the
`CLUSTER KEYSLOT` documentation (`foo` -> 12182, `somekey` -> 11058, `foo{hash_tag}` and
`bar{hash_tag}` -> 2515) and redis-py's own implementation on 2000 random keys. Each master
owns a range of slots; a client sent to the wrong node gets a `MOVED` (or, during resharding,
`ASK`) redirect, and cluster-aware clients cache the slot map.

A command that touches several keys (`MGET`, `MULTI`, a Lua script) only works when all keys
are in the same slot; otherwise it fails with `CROSSSLOT`. **Hash tags** solve this: if a key
contains `{...}` with at least one character inside, only that part is hashed, so
`{user1000}.following` and `{user1000}.followers` land in the same slot (3443) while
`user1000.following` and `user1000.followers` do not. The rules, all tested: only the first
`{` counts, up to the first `}` after it; `foo{}{bar}` hashes the whole key because the first
pair is empty; `x{y` has no tag. Overusing one tag puts all its keys on one node (a hot shard).
A cluster has only database 0, and pub/sub messages are broadcast to every node unless you use
sharded pub/sub (`SPUBLISH`).

```yaml
# Sketch: 3 masters + 3 replicas, docker compose -f cluster.yml up   (not run by this repo's tests)
x-node: &node
  image: redis:7.4
  command: redis-server --cluster-enabled yes --cluster-config-file nodes.conf
           --cluster-node-timeout 5000 --appendonly yes
services:
  n1: { <<: *node, networks: { c: { ipv4_address: 10.77.0.11 } } }
  n2: { <<: *node, networks: { c: { ipv4_address: 10.77.0.12 } } }
  n3: { <<: *node, networks: { c: { ipv4_address: 10.77.0.13 } } }
  n4: { <<: *node, networks: { c: { ipv4_address: 10.77.0.14 } } }
  n5: { <<: *node, networks: { c: { ipv4_address: 10.77.0.15 } } }
  n6: { <<: *node, networks: { c: { ipv4_address: 10.77.0.16 } } }
  create:
    image: redis:7.4
    depends_on: [n1, n2, n3, n4, n5, n6]
    entrypoint: ["sh", "-c"]
    command:
      - >
        sleep 3 && redis-cli --cluster create 10.77.0.11:6379 10.77.0.12:6379 10.77.0.13:6379
        10.77.0.14:6379 10.77.0.15:6379 10.77.0.16:6379 --cluster-replicas 1 --cluster-yes
    networks: [c]
networks:
  c:
    ipam: { config: [ { subnet: 10.77.0.0/24 } ] }
```

Each node also listens on its port + 10000 (16379) for the cluster bus. Clients outside the
Docker network cannot follow the redirects to 10.77.0.x addresses; connect from a container
on the same network (`redis-cli -c -h 10.77.0.11`) or set `cluster-announce-ip` per node.

## Syntax side by side

| | Redis | PostgreSQL | MySQL | MongoDB |
|---|---|---|---|---|
| Durability log | AOF (`appendfsync`) | WAL (`synchronous_commit`) | redo log + binlog (`innodb_flush_log_at_trx_commit`) | journal (`j: true` write concern) |
| Snapshot / backup | RDB, `BGSAVE` | `pg_basebackup`, `pg_dump` | `mysqldump`, Clone plugin | `mongodump`, filesystem snapshots |
| Replication | async, `REPLICAOF` | streaming, async or synchronous | async or semi-sync | replica set, majority write concern |
| Wait for replicas | `WAIT n ms` | `synchronous_standby_names` | `rpl_semi_sync_source_wait_for_replica_count` | `w: "majority"` |
| Automatic failover | Sentinel or Cluster | external (Patroni etc.) | InnoDB Cluster / Group Replication | built into replica sets |
| Sharding | Cluster, 16384 hash slots | extensions (Citus) | external (Vitess) or NDB | sharded clusters, chunk ranges or hashed |

## Run it

```bash
python3 redis/persistence/persistence.py
DBS=redis python3 -m pytest -q tests -k redis_persistence
```

## Trade-offs

- RDB alone is fine for a cache or data you can rebuild; use AOF (`everysec`) plus RDB for
  anything you cannot lose more than a second of.
- `appendfsync always` is the safest and by far the slowest; `no` leaves fsync to the OS.
- Sentinel: simple, one master holds all data. Cluster: more capacity and throughput, but
  multi-key operations need hash tags and clients must be cluster-aware.

## Common mistakes

- Running Redis as a primary database with persistence off, or with only hourly snapshots.
- Not leaving memory headroom for the fork during `BGSAVE` or an AOF rewrite.
- Sleeping a fixed time after `BGSAVE` instead of checking `rdb_saves` and
  `rdb_bgsave_in_progress`.
- Treating `WAIT` as a guarantee of no data loss on failover.
- In Cluster, using multi-key commands across slots (`CROSSSLOT`) or putting every key under
  one hash tag.
- Running fewer than three Sentinels, or all of them on the same machine as the master.
