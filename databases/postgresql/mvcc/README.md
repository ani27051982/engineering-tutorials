# MVCC and VACUUM: row versions, dead tuples, HOT updates and wraparound

Author: Animesh Kumar Dubey

PostgreSQL implements concurrency with multi-version concurrency control (MVCC) by keeping
old row versions in the table itself. An `UPDATE` never changes a row in place: it writes a
new version (a tuple) and marks the old one as ended; a `DELETE` only marks. Each tuple
records which transaction created it (`xmin`) and which one ended or locked it (`xmax`), and
every query reads only the versions its snapshot may see. Readers therefore never block
writers and writers never block readers. The cost is garbage: versions nobody can see any
more ("dead tuples") stay on disk until `VACUUM` reclaims them. This lesson makes all of that
visible with the hidden system columns, a second session and the statistics views.

| Script | [`postgresql.sql`](postgresql.sql) |
|---|---|
| Uses | its own `accounts` and `events` tables (the shared seed is loaded but not needed) |
| Checked results | [`expected.json`](expected.json); statistics, sizes and ages are printed with `-- show:` because they vary |

## How it works

| Column | Meaning |
|---|---|
| `xmin` | id of the transaction that inserted this version |
| `xmax` | id of the transaction that deleted or updated it, or that holds a row lock on it; 0 if none |
| `ctid` | physical location `(page, slot)`; changes whenever a new version is written |

What the lesson shows, step by step:

1. Three rows inserted by one statement share one `xmin`; their `xmax` is 0.
2. `UPDATE` of row 1 gives it a new `ctid` `(0,4)` and a new `xmin`; slot 1 still holds the old version.
3. Inside an open transaction, the new version's `xmin` equals `pg_current_xact_id()`.
4. A second session still reads the old version, and sees its `xmax` already filled in.
5. A rolled-back `DELETE` and a `SELECT ... FOR UPDATE` both leave a non-zero `xmax` on a live
   row: `xmax <> 0` does not mean "deleted". Visibility depends on whether that transaction
   committed (looked up in the commit log and cached in hint bits).
6. In `REPEATABLE READ`, a session keeps reading the version from its snapshot after another
   session commits a change, with no locks involved.
7. Deleting 500 of 1000 rows leaves 500 dead tuples (`pg_stat_user_tables.n_dead_tup`) and the
   same file size; `VACUUM` makes the space reusable but normally does not shrink the file.
8. `VACUUM FULL` rewrites the table compactly (new `ctid`s, file shrinks) under an
   `ACCESS EXCLUSIVE` lock.
9. HOT updates: changing a non-indexed column with free space on the page adds no index
   entries; changing an indexed column does (`n_tup_hot_upd` versus `n_tup_upd`).

### VACUUM and autovacuum

- `VACUUM` removes dead tuples that no running transaction can still see, records the free
  space in the free space map, updates the visibility map (pages where every tuple is visible
  to everyone, which index-only scans rely on) and freezes old tuples. It takes only a
  `SHARE UPDATE EXCLUSIVE` lock, so normal reads and writes continue.
- The autovacuum launcher vacuums a table when its dead tuples exceed
  `autovacuum_vacuum_threshold + autovacuum_vacuum_scale_factor * reltuples` (50 + 20 % by
  default), and since PostgreSQL 13 also after many inserts
  (`autovacuum_vacuum_insert_threshold`, `..._insert_scale_factor`). For big tables lower the
  scale factor per table with `ALTER TABLE ... SET (autovacuum_vacuum_scale_factor = 0.01)`.
- VACUUM can only remove versions older than the oldest snapshot still in use. A long-running
  transaction, an idle-in-transaction session that has written something, an abandoned replication
  slot or a forgotten prepared transaction holds that horizon back, and tables bloat while it is
  held.

### HOT updates

A heap-only tuple (HOT) update happens when no indexed column changes and the new version fits
on the same page. The new version is chained to the old one inside the page, no index is
touched, and the chain can be pruned by any later visit to the page without waiting for
`VACUUM`. To get more HOT updates: leave free space with `fillfactor` (for example 70 to 90 on
update-heavy tables) and do not index columns that change often. Since PostgreSQL 16, changes to
columns covered only by summarizing indexes (BRIN) no longer prevent HOT.

### Transaction id wraparound

Transaction ids are 32-bit counters compared with modulo-2^32 arithmetic: from any transaction's
point of view about 2.1 billion ids are in the past and 2.1 billion in the future. A tuple whose
`xmin` drifted more than 2^31 transactions into the past would suddenly look like it was created
in the future and become invisible. To prevent that, `VACUUM` **freezes** old tuples (marks them
as visible to everyone, independent of their `xmin`).

- `pg_class.relfrozenxid` and `pg_database.datfrozenxid` record the oldest unfrozen id; `age()` of
  them (printed by the lesson) is the distance to the limit.
- When a table's age exceeds `autovacuum_freeze_max_age` (200 million by default), an
  anti-wraparound autovacuum runs on it even if autovacuum is switched off for that table, and it
  cannot be cancelled by lock conflicts the way a normal autovacuum can.
- Past `vacuum_failsafe_age` (1.6 billion, PostgreSQL 14+) VACUUM skips index cleanup and cost
  delays to finish freezing as fast as possible.
- Close to the limit the server first warns (about 40 million ids left) and then refuses to start
  new transactions that need an id (about 3 million left) until a manual `VACUUM` of the oldest
  tables finishes.
- Multixact ids (used when several transactions lock the same row) have the same mechanism with
  `autovacuum_multixact_freeze_max_age`.

In practice: keep autovacuum on, monitor `age(datfrozenxid)`, and hunt down long transactions.

## Comparison with the other databases

| | PostgreSQL | MySQL 8.4 (InnoDB) | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| Where old versions live | in the table (dead tuples) | undo log | undo tablespace | tempdb version store (or the persistent version store with ADR) |
| Update | new tuple, old one marked | in place, old image to undo | in place, old image to undo | in place; version kept only if row versioning is on |
| Cleanup | VACUUM / autovacuum | purge threads | undo retention, automatic | version store cleanup task |
| Readers blocked by writers | never | never (consistent reads) | never | yes under default READ COMMITTED with locking; never with `READ_COMMITTED_SNAPSHOT ON` |
| Typical failure | table and index bloat, xid wraparound | long history list length | ORA-01555 snapshot too old | tempdb growth |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=postgresql/mvcc DB=postgresql      # prints the statistics too
make check LESSON=postgresql/mvcc
```

To follow along by hand, open two `psql` sessions and run the `-- session: b` parts in the second one.

## Trade-offs

- MVCC in the table makes rollbacks instant and readers free, but every update writes a whole new
  row version and, unless it is HOT, new entries in every index.
- Update-heavy, wide tables suffer most. Split rarely changed wide columns from frequently changed
  small ones, and keep indexes off columns that change constantly.
- `VACUUM FULL` (or `CLUSTER`) reclaims disk space but blocks the table; tools such as
  `pg_repack` do the same online.

## Common mistakes

- Turning autovacuum off "for performance" and later meeting bloat or a wraparound shutdown.
- Leaving sessions `idle in transaction`: after a write, or in `REPEATABLE READ`, they stop VACUUM
  from removing any row version that died since they began.
- Expecting `DELETE` to free disk space immediately.
- Reading `xmax <> 0` as "this row is deleted".
- Indexing a column that is updated on every request, which disables HOT for those updates.
- Using `ctid` as a stable row id: it changes on every update and after `VACUUM FULL`.
