-- MVCC and VACUUM in PostgreSQL: row versions, xmin/xmax, ctid, dead tuples, HOT updates
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=postgresql/mvcc DB=postgresql   (from databases/)
-- By hand: psql -f ../../sql/seed/postgresql.sql -f postgresql.sql in an empty schema; the
-- "-- session: b" parts need a second psql window (run them in the order of the script).
--
-- PostgreSQL never overwrites a row in place. An UPDATE writes a NEW version of the row
-- (a "tuple") and marks the old one as ended; a DELETE only marks it. Every tuple carries
-- hidden columns: xmin (the transaction that created it), xmax (the transaction that
-- deleted, updated or locked it, 0 if none) and ctid (its physical address: page, slot).
-- Each transaction sees the versions its snapshot allows, so readers never block writers.
-- The price: old versions ("dead tuples") pile up until VACUUM reclaims them.
-- Statistics and plans vary, so they are printed (-- show:) rather than checked.

-- A small table with free space on its page (fillfactor 70) and autovacuum switched off
-- for it, so nothing cleans up behind the lesson's back.
CREATE TABLE accounts (
    id      INTEGER PRIMARY KEY,
    owner   TEXT    NOT NULL,
    balance NUMERIC NOT NULL
) WITH (fillfactor = 70, autovacuum_enabled = false);

INSERT INTO accounts VALUES (1, 'Asha', 100), (2, 'Ravi', 200), (3, 'Mia', 300);

-- 1. The hidden columns. One INSERT statement is one transaction, so all three rows
--    share one xmin; xmax is 0 because nothing has ended them; ctid is (page, slot).
-- check: system_columns
SELECT id, ctid::text AS ctid, xmax::text AS xmax,
       (SELECT COUNT(DISTINCT xmin::text) FROM accounts) AS distinct_xmins
FROM accounts
ORDER BY id;

-- 2. An UPDATE creates a new tuple: new ctid (the next free slot), new xmin. The old
--    tuple is still on the page with its xmax set, invisible to new snapshots.
-- (A system column name cannot be reused for a user column, hence the aliases.)
CREATE TABLE before_update AS SELECT id, ctid AS old_ctid, xmin AS old_xmin FROM accounts;

UPDATE accounts SET balance = balance + 10 WHERE id = 1;

-- check: update_moves_the_row
SELECT a.id, b.old_ctid::text AS old_ctid, a.ctid::text AS new_ctid,
       a.xmin::text <> b.old_xmin::text AS new_xmin
FROM accounts a
JOIN before_update b USING (id)
ORDER BY a.id;

-- 3. Inside a transaction, the new version's xmin is that transaction's own id.
BEGIN;
UPDATE accounts SET balance = balance - 50 WHERE id = 2;

-- check: xmin_is_my_transaction
SELECT id, balance, xmin::text = pg_current_xact_id()::xid::text AS created_by_me
FROM accounts
WHERE id = 2;

-- 4. Another session still sees the OLD version (the update is not committed), and on
--    that old version xmax is now set: "someone is replacing this row".
-- session: b
-- check: other_session_sees_old_version
SELECT id, balance, xmax::text <> '0' AS xmax_set
FROM accounts
WHERE id = 2;

-- session: a
COMMIT;

-- session: b
-- check: after_commit
SELECT id, balance, xmax::text AS xmax
FROM accounts
WHERE id = 2;

-- 5. xmax is also set by a ROLLED BACK delete and by row locks, so "xmax <> 0" does not
--    mean "deleted". Visibility checks look up whether that transaction committed.
-- session: a
BEGIN;
DELETE FROM accounts WHERE id = 3;
ROLLBACK;

-- check: rolled_back_delete
SELECT id, owner, xmax::text <> '0' AS xmax_set
FROM accounts
WHERE id = 3;

-- 6. SELECT ... FOR UPDATE writes the locker's id into xmax without creating a new
--    version. Session b sees the lock and, with NOWAIT, fails instead of waiting.
BEGIN;
SELECT id FROM accounts WHERE id = 1 FOR UPDATE;

-- session: b
-- check: lock_shows_in_xmax
SELECT id, balance, xmax::text <> '0' AS xmax_set FROM accounts WHERE id = 1;

-- expect-error
SELECT id FROM accounts WHERE id = 1 FOR UPDATE NOWAIT;

-- A writer waits for the lock; lock_timeout turns a long wait into an error.
SET lock_timeout = '50ms';

-- expect-error
UPDATE accounts SET balance = 0 WHERE id = 1;

RESET lock_timeout;

-- session: a
COMMIT;

-- 7. Snapshots: in REPEATABLE READ a transaction keeps the snapshot of its first query.
--    Session a commits a change; session b keeps reading the version it started with,
--    because that version still exists on disk. No locks were needed for either.
-- session: b
BEGIN ISOLATION LEVEL REPEATABLE READ;

-- check: snapshot_before
SELECT id, balance FROM accounts WHERE id = 1;

-- session: a
UPDATE accounts SET balance = 999 WHERE id = 1;

-- session: b
-- check: snapshot_still_old
SELECT id, balance FROM accounts WHERE id = 1;

COMMIT;

-- check: snapshot_after_commit
SELECT id, balance FROM accounts WHERE id = 1;

-- session: a

-- 8. Dead tuples. Delete half of a 1000-row table: the rows are gone for queries but
--    their tuples still occupy the pages until VACUUM. pg_stat_force_next_flush makes
--    this backend publish its counters as soon as the statement ends, instead of up to a
--    second later, so the statistics view below is current.
CREATE TABLE events (id INTEGER PRIMARY KEY, payload TEXT) WITH (autovacuum_enabled = false);
INSERT INTO events SELECT n, repeat('x', 100) FROM generate_series(1, 1000) n;
DELETE FROM events WHERE id % 2 = 0;
SELECT pg_stat_force_next_flush();

-- check: live_rows
SELECT COUNT(*) AS live_rows FROM events;

-- show: dead_tuples_before_vacuum
SELECT relname, n_live_tup, n_dead_tup, n_tup_del, last_vacuum, last_autovacuum
FROM pg_stat_user_tables
WHERE relname = 'events' AND schemaname = current_schema();

-- show: table_size_before_vacuum
SELECT pg_size_pretty(pg_relation_size('events')) AS heap_size;

-- 9. VACUUM marks the dead tuples' space reusable (the file normally does not shrink,
--    except for empty pages at the very end). It cannot run inside a transaction block.
VACUUM events;
SELECT pg_stat_force_next_flush();

-- show: dead_tuples_after_vacuum
SELECT relname, n_live_tup, n_dead_tup, vacuum_count, last_vacuum IS NOT NULL AS vacuumed
FROM pg_stat_user_tables
WHERE relname = 'events' AND schemaname = current_schema();

-- show: table_size_after_vacuum
SELECT pg_size_pretty(pg_relation_size('events')) AS heap_size;

-- 10. VACUUM FULL rewrites the table into a new file: it returns space to the operating
--     system and renumbers the ctids, but holds an ACCESS EXCLUSIVE lock the whole time.
--     The live tuples are copied in physical order: id 3 was never updated (slot 3), id 2
--     and id 1 got new versions later in the page, so the new ctids run in reverse id
--     order. A table has no inherent row order; only ORDER BY gives one.
VACUUM FULL accounts;

-- check: ctids_after_vacuum_full
SELECT id, balance, ctid::text AS ctid FROM accounts ORDER BY id;

-- 11. HOT (heap-only tuple) updates. When an UPDATE changes no indexed column and the new
--     version fits on the same page, PostgreSQL chains it to the old one and adds NO new
--     index entries; the next page visit can prune the old version without VACUUM.
--     Free space from fillfactor < 100 is what makes room for HOT on busy tables.
--     Updating an indexed column is never HOT.
CREATE INDEX accounts_owner ON accounts (owner);

UPDATE accounts SET balance = balance + 1;                 -- 3 HOT updates (balance is not indexed)
UPDATE accounts SET owner = owner || '!' WHERE id = 1;     -- not HOT: owner is indexed
SELECT pg_stat_force_next_flush();

-- show: hot_updates
SELECT relname, n_tup_upd, n_tup_hot_upd, n_dead_tup
FROM pg_stat_user_tables
WHERE relname = 'accounts' AND schemaname = current_schema();

-- The new versions of HOT updates stay on page 0 (they must: a HOT chain never leaves its page).
-- check: hot_versions_same_page
SELECT id, (ctid::text::point)[0]::int AS page
FROM accounts
ORDER BY id;

-- 12. Autovacuum. A table is vacuumed when its dead tuples exceed
--     autovacuum_vacuum_threshold + autovacuum_vacuum_scale_factor * reltuples
--     (defaults 50 + 20 % of the rows), and analyzed by the analogous analyze settings.
--     Inserts alone trigger it too (autovacuum_vacuum_insert_threshold, PG 13+).
-- show: autovacuum_settings
SELECT name, setting, unit
FROM pg_settings
WHERE name LIKE 'autovacuum%' OR name IN ('vacuum_freeze_min_age', 'vacuum_freeze_table_age')
ORDER BY name;

-- Large tables need a smaller scale factor (20 % of a billion rows is a lot of garbage);
-- set it per table. Storage parameters live in pg_class.reloptions.
ALTER TABLE events SET (autovacuum_enabled = true, autovacuum_vacuum_scale_factor = 0.01,
                        autovacuum_vacuum_threshold = 1000);

-- check: table_storage_parameters
SELECT c.relname, opt
FROM pg_class c
CROSS JOIN LATERAL unnest(c.reloptions) AS opt
WHERE c.relnamespace = current_schema()::regnamespace AND c.relname IN ('accounts', 'events')
ORDER BY c.relname, opt;

-- 13. Transaction ids are 32-bit and compared modulo 2^32, so old rows must be "frozen"
--     before their xmin is about 2 billion transactions old (see the README). age()
--     shows how far each database and table is from that limit.
-- show: xid_age
SELECT datname, age(datfrozenxid) AS xid_age, current_setting('autovacuum_freeze_max_age') AS freeze_max_age
FROM pg_database
WHERE datname = current_database();

VACUUM (FREEZE) accounts;

-- show: table_xid_age_after_freeze
SELECT relname, age(relfrozenxid) AS table_xid_age
FROM pg_class
WHERE relnamespace = current_schema()::regnamespace AND relname IN ('accounts', 'events')
ORDER BY relname;
