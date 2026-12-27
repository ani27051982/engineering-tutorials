-- Indexes: B-tree basics, composite and covering indexes, partial and expression
-- indexes, unique indexes, reading plans and sargability (PostgreSQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/indexes DB=postgresql   (from databases/)
-- By hand: psql -f ../seed/postgresql.sql -f postgresql.sql in an empty schema.
--
-- An index is a second, sorted copy of some columns with a pointer back to each row,
-- kept as a B-tree so the database can jump to a value in a few page reads instead of
-- scanning the whole table. Plans depend on table size, statistics and version, so this
-- script only prints them (make run); what it compares with expected.json is that the
-- queries return the right rows and that the catalog holds exactly the indexes we built.

-- Setup: 10 000 events. A cross join of a ten-row digits table makes the rows the same
-- way in every database. user_id has 500 values (20 rows each), 1 in 50 rows is 'open',
-- created_at spans 2024-01-01 to 2025-12-30, emails are in mixed case on purpose.
CREATE TABLE digits (d INTEGER PRIMARY KEY);
INSERT INTO digits VALUES (0), (1), (2), (3), (4), (5), (6), (7), (8), (9);

CREATE TABLE events (
    event_id     INTEGER PRIMARY KEY,
    user_id      INTEGER NOT NULL,
    status       VARCHAR(10) NOT NULL,
    email        VARCHAR(100) NOT NULL,
    amount       NUMERIC(10,2) NOT NULL,
    created_at   DATE NOT NULL,
    external_ref VARCHAR(20) NOT NULL
);

INSERT INTO events (event_id, user_id, status, email, amount, created_at, external_ref)
SELECT n,
       MOD(n, 500) + 1,
       CASE WHEN MOD(n, 50) = 0 THEN 'open' ELSE 'closed' END,
       CONCAT(CONCAT('User', MOD(n, 500) + 1), '@Example.com'),
       MOD(n, 100),
       DATE '2024-01-01' + MOD(n, 730),
       CONCAT('EXT', n)
FROM (SELECT a.d * 1000 + b.d * 100 + c.d * 10 + e.d AS n
      FROM digits a CROSS JOIN digits b CROSS JOIN digits c CROSS JOIN digits e) numbers;

-- Fresh statistics, so the planner knows the table's size and value distribution.
ANALYZE events;

-- 1. B-tree basics. Without an index on user_id, finding one user's 20 rows means a
--    sequential scan of all 10 000. With it: an index scan (or a bitmap index scan, which
--    collects the matching row addresses first and then reads the table pages in order).
-- show: plan_no_index
EXPLAIN SELECT event_id, amount FROM events WHERE user_id = 42;

CREATE INDEX ix_events_user ON events (user_id);

-- show: plan_with_index
EXPLAIN SELECT event_id, amount FROM events WHERE user_id = 42;

-- check: lookup_by_user
SELECT COUNT(*) AS events, SUM(amount) AS total FROM events WHERE user_id = 42;

-- 2. Composite index: (user_id, created_at) is sorted by user_id, then by created_at
--    inside each user, like a phone book sorted by surname then first name. It serves
--    "user_id = ?", "user_id = ? AND created_at range" and "user_id = ? ORDER BY
--    created_at" (the left prefix). It does NOT help "created_at = ?" alone, just as a
--    phone book does not help find everyone called Priya.
--    Put equality columns first and the range column last.
CREATE INDEX ix_events_user_time ON events (user_id, created_at);

-- show: plan_left_prefix_used
EXPLAIN SELECT event_id FROM events
WHERE user_id = 42 AND created_at >= DATE '2025-01-01';

-- show: plan_left_prefix_missing
EXPLAIN SELECT event_id FROM events WHERE created_at = DATE '2025-01-01';

-- check: user_in_2025
SELECT COUNT(*) AS events FROM events WHERE user_id = 42 AND created_at >= DATE '2025-01-01';

--    The composite index makes the single-column index on user_id redundant: anything
--    ix_events_user can do, the left prefix of ix_events_user_time does too. Redundant
--    indexes cost disk, memory and time on every INSERT/UPDATE/DELETE.
DROP INDEX ix_events_user;

-- 3. Covering index: if the index holds every column the query needs, the table is not
--    read at all ("Index Only Scan"). PostgreSQL 11+ (and SQL Server) can carry extra
--    non-key columns with INCLUDE: they are stored in the leaf pages but not sorted on.
--    (Index-only scans also need the visibility map to be current, which VACUUM keeps.)
CREATE INDEX ix_events_user_cover ON events (user_id) INCLUDE (amount);
VACUUM ANALYZE events;

-- show: plan_covering
EXPLAIN SELECT user_id, SUM(amount) FROM events WHERE user_id = 42 GROUP BY user_id;

-- 4. Partial index: index only the rows a query cares about. 'open' events are 2% of the
--    table, so an index of just those has 200 entries instead of 10,000 and is cheaper to
--    maintain. The query's WHERE must imply the index's WHERE for the planner to use it.
CREATE INDEX ix_events_open ON events (user_id) WHERE status = 'open';

-- show: plan_partial
EXPLAIN SELECT event_id FROM events WHERE status = 'open' AND user_id = 51;

-- check: open_events_for_user
SELECT COUNT(*) AS open_events FROM events WHERE status = 'open' AND user_id = 51;

-- 5. Expression index and sargability. "Sargable" (Search ARGument ABLE) means the
--    predicate can use an index: column OP value. Wrapping the column in a function
--    hides it: an index on email cannot find LOWER(email) = '...', because the index is
--    sorted by email, not by LOWER(email). Either index the expression itself...
CREATE INDEX ix_events_email_lower ON events (LOWER(email));
ANALYZE events;

-- show: plan_expression_index
EXPLAIN SELECT event_id FROM events WHERE LOWER(email) = 'user42@example.com';

-- check: case_insensitive_lookup
SELECT COUNT(*) AS events FROM events WHERE LOWER(email) = 'user42@example.com';

--    ...or rewrite the predicate so the bare column is compared with a range. A month
--    filter written with EXTRACT cannot seek into the index on created_at (at best it
--    reads the whole index); the equivalent half-open range seeks straight to March and
--    returns exactly the same rows.
CREATE INDEX ix_events_created ON events (created_at);

-- show: plan_not_sargable
EXPLAIN SELECT COUNT(*) FROM events WHERE EXTRACT(YEAR FROM created_at) = 2025 AND EXTRACT(MONTH FROM created_at) = 3;

-- show: plan_sargable
EXPLAIN SELECT COUNT(*) FROM events WHERE created_at >= DATE '2025-03-01' AND created_at < DATE '2025-04-01';

-- check: sargable_rewrite_same_rows
SELECT (SELECT COUNT(*) FROM events
        WHERE EXTRACT(YEAR FROM created_at) = 2025 AND EXTRACT(MONTH FROM created_at) = 3) AS with_function,
       (SELECT COUNT(*) FROM events
        WHERE created_at >= DATE '2025-03-01' AND created_at < DATE '2025-04-01') AS with_range;

-- 6. Unique index: the index refuses a second row with the same key. A PRIMARY KEY or
--    UNIQUE constraint creates one behind the scenes.
CREATE UNIQUE INDEX ux_events_external_ref ON events (external_ref);

-- expect-error
INSERT INTO events (event_id, user_id, status, email, amount, created_at, external_ref)
VALUES (10001, 1, 'open', 'x@example.com', 1, DATE '2025-01-01', 'EXT7');

--    NULLs: in PostgreSQL, MySQL and Oracle a unique index accepts any number of NULLs
--    (NULL is not equal to NULL). SQL Server accepts only ONE NULL. PostgreSQL 15+ can
--    opt into SQL Server's behaviour with UNIQUE NULLS NOT DISTINCT.
CREATE TABLE accounts (account_id INTEGER PRIMARY KEY, tax_code VARCHAR(20));
CREATE UNIQUE INDEX ux_accounts_tax_code ON accounts (tax_code);
INSERT INTO accounts VALUES (1, NULL);
INSERT INTO accounts VALUES (2, NULL);
INSERT INTO accounts VALUES (3, 'GB123');

-- expect-error
INSERT INTO accounts VALUES (4, 'GB123');

-- check: nulls_in_unique_index
SELECT COUNT(*) AS accounts, COUNT(tax_code) AS with_tax_code FROM accounts;

-- 7. The catalog: which indexes exist on events, and are they unique? pg_indexes is the
--    friendly view (indexdef holds the full CREATE INDEX text). The primary key index is
--    left out because every database names it differently.
-- check: index_list unordered
SELECT indexname AS index_name,
       CASE WHEN indexdef LIKE 'CREATE UNIQUE INDEX%' THEN 1 ELSE 0 END AS is_unique
FROM pg_indexes
WHERE schemaname = current_schema()
  AND tablename = 'events'
  AND (indexname LIKE 'ix%' OR indexname LIKE 'ux%');

--    Columns in key order (INCLUDE columns follow the key columns). pg_index.indkey lists
--    the table column numbers; an expression index has 0 there, so the plain indexes are
--    picked by name.
-- check: index_columns
SELECT i.relname AS index_name, k.ord AS position, a.attname AS column_name
FROM pg_index ix
JOIN pg_class i     ON i.oid = ix.indexrelid
JOIN pg_class t     ON t.oid = ix.indrelid
JOIN pg_namespace n ON n.oid = t.relnamespace
CROSS JOIN LATERAL unnest(ix.indkey::int2[]) WITH ORDINALITY AS k(attnum, ord)
JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum = k.attnum
WHERE n.nspname = current_schema()
  AND t.relname = 'events'
  AND i.relname IN ('ix_events_user_time', 'ix_events_user_cover', 'ux_events_external_ref')
ORDER BY i.relname, k.ord;

-- 8. Reading plans. EXPLAIN shows the plan the planner WOULD use, with estimated rows
--    and costs. EXPLAIN ANALYZE also RUNS the query and adds the actual rows and times
--    per step; BUFFERS adds pages read. Compare estimated and actual rows: a big gap
--    means stale or missing statistics. (EXPLAIN ANALYZE of an UPDATE really updates:
--    wrap it in BEGIN ... ROLLBACK.)
-- show: plan_analyze
EXPLAIN (ANALYZE, BUFFERS, COSTS OFF, TIMING OFF)
SELECT e.user_id, COUNT(*)
FROM events e
WHERE e.user_id BETWEEN 40 AND 45 AND e.created_at >= DATE '2025-01-01'
GROUP BY e.user_id;
