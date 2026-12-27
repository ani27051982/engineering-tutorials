# Transactions, read/write concerns, replica sets and sharding

Author: Animesh Kumar Dubey

Every write to a **single document** in MongoDB is atomic, embedded arrays included, which
is why a well-designed schema rarely needs more. When one action must change several
documents together (move store credit from one customer to another and record it in a
ledger), MongoDB has multi-document ACID transactions with snapshot isolation. They run
inside a **session** and need a **replica set** or a sharded cluster, because they are built
on the replication machinery. This lesson runs transactions on the one-member replica set
from `docker-compose.yml`, then looks at what that replica set reports, what read and
write concerns change, and why sharding commands only exist on a `mongos` router.

| File | [`transactions.py`](transactions.py) |
|---|---|
| Data | three store-credit wallets (customers 1 to 3) and a `ledger` collection |
| Database | `t_mongodb_transactions` |
| Tests | `tests/unit/test_mongodb_transactions.py`, `tests/integration/test_mongodb_transactions_integration.py`, golden `mongodb-transactions.txt` |

## How it works

### The callback API

```python
with client.start_session() as session:
    session.with_transaction(
        lambda s: transfer_steps(db, s, source, target, amount),
        read_concern=ReadConcern("snapshot"),
        write_concern=WriteConcern("majority"),
        read_preference=ReadPreference.PRIMARY)
```

`with_transaction` starts the transaction, runs the callback, and commits. If the
callback raises, it aborts and re-raises (the transfer of 400 from a wallet holding 300
raises `InsufficientFunds`, and nothing changes, not even the ledger). The callback has to
notice trouble itself: an update that matches no document is not an error, so the transfer
checks `matched_count` of the credit as well. Without that, a transfer to a wallet that does
not exist would commit the debit and lose the money. `with_transaction` also handles the
two retryable failures for you, for up to 120 seconds:

- an error labelled **TransientTransactionError** (a write conflict, a failover, a network
  error mid-transaction): the whole callback runs again;
- **UnknownTransactionCommitResult** on commit: the commit is retried.

So the callback must be safe to run twice: no emails or payments inside it.

### By hand

`session.start_transaction()`, then every operation with `session=session`, then
`commit_transaction()` or `abort_transaction()`. The lesson aborts a transfer after
reading its own uncommitted writes inside the session: both changes disappear.

### Isolation and conflicts

A transaction reads from a snapshot and its writes are invisible to everyone else until
commit (wallet 3 is 250 inside, still 200 outside, 250 after commit). When two transactions
write the same document, the second does **not** wait for a lock: it fails at once with
`WriteConflict` (code 112), labelled `TransientTransactionError`. The lesson provokes such
a conflict inside `with_transaction` and shows the callback ran twice and the second try
succeeded.

Limits worth knowing: a transaction may live 60 seconds by default
(`transactionLifetimeLimitSeconds`), and long transactions hold WiredTiger cache. Keep
them small and short.

### Read concern, write concern, read preference

| Setting | Values | Meaning |
|---|---|---|
| read concern | `local` (default), `available`, `majority`, `linearizable`, `snapshot` | how durable the data you read must be; `majority` never returns data a failover could roll back |
| write concern | `w: 0`, `w: 1`, `w: "majority"` (default since 5.0), `w: <n>`, `j`, `wtimeout` | how many members must have the write before the reply |
| read preference | `primary` (default), `primaryPreferred`, `secondary`, `secondaryPreferred`, `nearest` | which member serves reads (with `maxStalenessSeconds` and tag sets) |

`getDefaultRWConcern` shows the cluster defaults. Two lessons from the run: `w=2` on a
one-member set fails with `UnsatisfiableWriteConcern`, **but the write was applied** (a
write concern error is about the acknowledgement, never a rollback); and `secondary`
read preference finds no member, while `secondaryPreferred` falls back to the primary.

With `directConnection=true` (the URL the lessons use) the driver treats the server as a
standalone ("Single" topology) and ignores read preference for server selection. To let
read preferences choose members, connect with `replicaSet=rs0` and without
`directConnection`; `read_preference_results()` does exactly that.

### Replica sets

A replica set is one **primary** that takes writes and **secondaries** that copy its
**oplog** (a capped collection of operations) and apply it. `hello` is what drivers call to
discover the topology (`setName`, `isWritablePrimary`, `hosts`); `rs.status()` in mongosh
(`replSetGetStatus`) shows each member's state and health:

```
{ set: "rs0", myState: 1, members: [ { name, stateStr: "PRIMARY", health: 1, optime, ... } ],
  majorityVoteCount: 1, writeMajorityCount: 1, ... }
```

If the primary becomes unreachable, the secondaries hold an **election** (after
`electionTimeoutMillis`, 10 seconds by default): a member with an up-to-date oplog that
wins a majority of votes becomes primary. That is why replica sets have an odd number of
voting members (3, 5, 7). Writes acknowledged with `w: "majority"` survive an election;
`w: 1` writes not yet replicated are rolled back.

### Sharding

Sharding splits one collection across several replica sets (**shards**) by a **shard key**.

- The key's value range is divided into **chunks** (128 MB by default since 6.0); the
  **balancer** moves chunks between shards to even out the data.
- **Ranged** keys (`{order_date: 1}`) keep neighbouring values together, good for range
  queries, but a monotonically increasing key sends every new insert to the last chunk.
- **Hashed** keys (`{customer_id: "hashed"}`) spread values evenly, but a range query
  must ask every shard.
- Applications connect to **mongos** routers, which use the routing table stored on the
  **config servers** (a replica set) to send each query to the right shards. A query
  without the shard key goes to all shards (scatter-gather).
- Choose a key with high cardinality, even frequency and present in most queries. A key
  can be refined (`refineCollectionShardKey`, 4.4+) or changed (`reshardCollection`, 5.0+).

None of this runs on a replica set member: `shardCollection` there fails with
`CommandNotFound`, and `hello` has no `msg: "isdbgrid"`, which is how a client recognises
`mongos`. A minimal local sharded cluster for experiments (not used by the tests):

```yaml
# docker-compose.sharded.yml: one config server, two one-member shards, one mongos
services:
  config:
    image: mongo:8.0
    command: ["--configsvr", "--replSet", "cfg", "--port", "27019", "--bind_ip_all"]
  shard1:
    image: mongo:8.0
    command: ["--shardsvr", "--replSet", "shard1", "--port", "27018", "--bind_ip_all"]
  shard2:
    image: mongo:8.0
    command: ["--shardsvr", "--replSet", "shard2", "--port", "27018", "--bind_ip_all"]
  mongos:
    image: mongo:8.0
    command: ["mongos", "--configdb", "cfg/config:27019", "--port", "27017", "--bind_ip_all"]
    ports: ["27020:27017"]
    depends_on: [config, shard1, shard2]
```

```bash
docker compose -f docker-compose.sharded.yml up -d
docker compose -f docker-compose.sharded.yml exec config mongosh --port 27019 --eval 'rs.initiate({_id: "cfg", configsvr: true, members: [{_id: 0, host: "config:27019"}]})'
docker compose -f docker-compose.sharded.yml exec shard1 mongosh --port 27018 --eval 'rs.initiate({_id: "shard1", members: [{_id: 0, host: "shard1:27018"}]})'
docker compose -f docker-compose.sharded.yml exec shard2 mongosh --port 27018 --eval 'rs.initiate({_id: "shard2", members: [{_id: 0, host: "shard2:27018"}]})'
# when the three report PRIMARY (rs.status()), restart mongos if it gave up, then:
docker compose -f docker-compose.sharded.yml exec mongos mongosh --eval '
  sh.addShard("shard1/shard1:27018"); sh.addShard("shard2/shard2:27018");
  sh.shardCollection("shop.orders", {customer_id: "hashed"}); sh.status()'
```

Production clusters use three members per replica set (config servers included) and at
least two `mongos`.

## Syntax side by side

| | MongoDB | PostgreSQL ([`../../sql/transactions`](../../sql/transactions)) |
|---|---|---|
| start | `session.start_transaction()` | `BEGIN` |
| end | `commit_transaction()` / `abort_transaction()` | `COMMIT` / `ROLLBACK` |
| isolation | snapshot | `READ COMMITTED` by default, `REPEATABLE READ`, `SERIALIZABLE` |
| two writers, one row | second fails at once (`WriteConflict`), retry | second waits for the lock |
| retry helper | `with_transaction` | application code |
| needs | a replica set or sharded cluster | nothing |

## Run it

```bash
python mongodb/transactions/transactions.py
DBS=mongodb python -m pytest -q tests -k mongodb_transactions
```

## When to use transactions

- Several documents that must change together: transfers, an order plus stock levels, a
  write plus its audit record.
- Not as a substitute for schema design: if most operations need a transaction, the data
  that changes together probably belongs in one document.

## Common mistakes

- Forgetting `session=session` on one operation: it runs outside the transaction and is
  not rolled back.
- Catching every exception inside the callback, which turns an abort or a retry into a
  silent commit of half the work.
- Side effects inside the callback (it can run more than once).
- Not checking `matched_count`: half a transfer commits when the target does not exist.
- Reading a write concern error as "the write did not happen".
- Long-running transactions (60 second limit, cache pressure).
- Choosing a monotonically increasing ranged shard key (all inserts hit one shard).
