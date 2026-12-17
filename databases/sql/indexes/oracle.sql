-- Indexes: B-tree basics, composite and covering indexes, partial and expression
-- indexes, unique indexes, reading plans and sargability (Oracle)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/indexes DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../seed/oracle.sql, then @oracle.sql.
--
-- An index is a second, sorted copy of some columns with a pointer (the ROWID) back to
-- each row, kept as a B-tree so the database can jump to a value in a few block reads
-- instead of scanning the whole table. Plans depend on table size, statistics and
-- version, so this script only prints them (make run); what it compares with
-- expected.json is that the queries return the right rows and that the catalog holds
-- exactly the indexes we built.

-- Setup: 10 000 events. A cross join of a ten-row digits table makes the rows the same
-- way in every database. user_id has 500 values (20 rows each), 1 in 50 rows is 'open',
-- created_at spans 2024-01-01 to 2025-12-30, emails are in mixed case on purpose.
CREATE TABLE digits (d INTEGER PRIMARY KEY);
INSERT INTO digits VALUES (0), (1), (2), (3), (4), (5), (6), (7), (8), (9);

CREATE TABLE events (
    event_id     INTEGER PRIMARY KEY,
    user_id      INTEGER NOT NULL,
    status       VARCHAR2(10) NOT NULL,
    email        VARCHAR2(100) NOT NULL,
    amount       NUMBER(10,2) NOT NULL,
    created_at   DATE NOT NULL,
    external_ref VARCHAR2(20) NOT NULL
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
COMMIT;

-- Fresh statistics, so the optimizer knows the table's size and value distribution.
BEGIN
    DBMS_STATS.GATHER_TABLE_STATS(USER, 'EVENTS');
END;
/

-- 1. B-tree basics. Without an index on user_id, finding one user's 20 rows means a
--    TABLE ACCESS FULL of all 10 000. With it: INDEX RANGE SCAN, then TABLE ACCESS BY
--    INDEX ROWID BATCHED to fetch the other columns.
--    EXPLAIN PLAN FOR stores the plan in PLAN_TABLE; DBMS_XPLAN.DISPLAY formats it.
EXPLAIN PLAN FOR SELECT event_id, amount FROM events WHERE user_id = 42;
-- show: plan_no_index
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, NULL, 'BASIC +ROWS +PREDICATE'));

CREATE INDEX ix_events_user ON events (user_id);

EXPLAIN PLAN FOR SELECT event_id, amount FROM events WHERE user_id = 42;
-- show: plan_with_index
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, NULL, 'BASIC +ROWS +PREDICATE'));

-- check: lookup_by_user
SELECT COUNT(*) AS events, SUM(amount) AS total FROM events WHERE user_id = 42;

-- 2. Composite index: (user_id, created_at) is sorted by user_id, then by created_at
--    inside each user, like a phone book sorted by surname then first name. It serves
--    "user_id = ?", "user_id = ? AND created_at range" and "user_id = ? ORDER BY
--    created_at" (the left prefix). It does not help "created_at = ?" alone, just as a
--    phone book does not help find everyone called Priya. (Oracle can sometimes use an
--    INDEX SKIP SCAN there, one probe per distinct user_id: only cheap when the first
--    column has few distinct values.) Put equality columns first, the range column last.
CREATE INDEX ix_events_user_time ON events (user_id, created_at);

EXPLAIN PLAN FOR SELECT event_id FROM events
WHERE user_id = 42 AND created_at >= DATE '2025-01-01';
-- show: plan_left_prefix_used
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, NULL, 'BASIC +ROWS +PREDICATE'));

EXPLAIN PLAN FOR SELECT event_id FROM events WHERE created_at = DATE '2025-01-01';
-- show: plan_left_prefix_missing
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, NULL, 'BASIC +ROWS +PREDICATE'));

-- check: user_in_2025
SELECT COUNT(*) AS events FROM events WHERE user_id = 42 AND created_at >= DATE '2025-01-01';

--    The composite index makes the single-column index on user_id redundant: anything
--    ix_events_user can do, the left prefix of ix_events_user_time does too. Redundant
--    indexes cost disk, memory and time on every INSERT/UPDATE/DELETE. (Before dropping
--    an index in production, ALTER INDEX ... INVISIBLE hides it from the optimizer
--    while still maintaining it, so it can be brought back instantly.)
DROP INDEX ix_events_user;

-- 3. Covering index: if the index holds every column the query needs, the table is not
--    read at all (no TABLE ACCESS line under the INDEX RANGE SCAN). Oracle has no
--    INCLUDE clause, so the extra column becomes a trailing key column.
CREATE INDEX ix_events_user_cover ON events (user_id, amount);

EXPLAIN PLAN FOR SELECT user_id, SUM(amount) FROM events WHERE user_id = 42 GROUP BY user_id;
-- show: plan_covering
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, NULL, 'BASIC +ROWS +PREDICATE'));

-- 4. Partial index: Oracle has no CREATE INDEX ... WHERE, but a B-tree index never
--    stores an entry whose key columns are ALL NULL. So a function-based index on an
--    expression that is NULL for the uninteresting rows holds only the interesting
--    ones: here 200 'open' rows instead of 10 000. The query must repeat the expression.
CREATE INDEX ix_events_open ON events (CASE WHEN status = 'open' THEN user_id END);

EXPLAIN PLAN FOR SELECT event_id FROM events WHERE (CASE WHEN status = 'open' THEN user_id END) = 51;
-- show: plan_partial
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, NULL, 'BASIC +ROWS +PREDICATE'));

-- check: open_events_for_user
SELECT COUNT(*) AS open_events FROM events WHERE (CASE WHEN status = 'open' THEN user_id END) = 51;

-- 5. Expression (function-based) index and sargability. "Sargable" (Search ARGument
--    ABLE) means the predicate can use an index: column OP value. Wrapping the column in
--    a function hides it: an index on email cannot find LOWER(email) = '...', because
--    the index is sorted by email, not by LOWER(email). Either index the expression...
--    Statistics are gathered again because a function-based index adds a hidden virtual
--    column that needs its own statistics.
CREATE INDEX ix_events_email_lower ON events (LOWER(email));
BEGIN
    DBMS_STATS.GATHER_TABLE_STATS(USER, 'EVENTS');
END;
/

EXPLAIN PLAN FOR SELECT event_id FROM events WHERE LOWER(email) = 'user42@example.com';
-- show: plan_expression_index
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, NULL, 'BASIC +ROWS +PREDICATE'));

-- check: case_insensitive_lookup
SELECT COUNT(*) AS events FROM events WHERE LOWER(email) = 'user42@example.com';

--    ...or rewrite the predicate so the bare column is compared with a range. A month
--    filter written with EXTRACT (or TRUNC(created_at, 'MM')) cannot seek into the index
--    on created_at (at best it reads the whole index, INDEX FAST FULL SCAN); the
--    half-open range seeks straight to March and returns exactly the same rows.
CREATE INDEX ix_events_created ON events (created_at);

EXPLAIN PLAN FOR SELECT COUNT(*) FROM events WHERE EXTRACT(YEAR FROM created_at) = 2025 AND EXTRACT(MONTH FROM created_at) = 3;
-- show: plan_not_sargable
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, NULL, 'BASIC +ROWS +PREDICATE'));

EXPLAIN PLAN FOR SELECT COUNT(*) FROM events WHERE created_at >= DATE '2025-03-01' AND created_at < DATE '2025-04-01';
-- show: plan_sargable
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, NULL, 'BASIC +ROWS +PREDICATE'));

-- check: sargable_rewrite_same_rows
SELECT (SELECT COUNT(*) FROM events
        WHERE EXTRACT(YEAR FROM created_at) = 2025 AND EXTRACT(MONTH FROM created_at) = 3) AS with_function,
       (SELECT COUNT(*) FROM events
        WHERE created_at >= DATE '2025-03-01' AND created_at < DATE '2025-04-01') AS with_range;

-- 6. Unique index: the index refuses a second row with the same key (ORA-00001). A
--    PRIMARY KEY or UNIQUE constraint creates or reuses one behind the scenes.
CREATE UNIQUE INDEX ux_events_external_ref ON events (external_ref);

-- expect-error
INSERT INTO events (event_id, user_id, status, email, amount, created_at, external_ref)
VALUES (10001, 1, 'open', 'x@example.com', 1, DATE '2025-01-01', 'EXT7');

--    NULLs: in Oracle, PostgreSQL and MySQL a unique index accepts any number of NULLs.
--    In Oracle the reason is the rule from pattern 4: all-NULL keys are not stored at all.
--    (With two columns, (NULL, 'x') IS stored, so two such rows do collide.)
--    SQL Server accepts only ONE NULL.
CREATE TABLE accounts (account_id INTEGER PRIMARY KEY, tax_code VARCHAR2(20));
CREATE UNIQUE INDEX ux_accounts_tax_code ON accounts (tax_code);
INSERT INTO accounts VALUES (1, NULL);
INSERT INTO accounts VALUES (2, NULL);
INSERT INTO accounts VALUES (3, 'GB123');

-- expect-error
INSERT INTO accounts VALUES (4, 'GB123');
COMMIT;

-- check: nulls_in_unique_index
SELECT COUNT(*) AS accounts, COUNT(tax_code) AS with_tax_code FROM accounts;

-- 7. The catalog: USER_INDEXES (one row per index; ALL_ / DBA_ for other schemas) and
--    USER_IND_COLUMNS (one row per column). Oracle stores unquoted names in upper case,
--    hence the LOWER. The primary key index (a SYS_C... name) is left out.
-- check: index_list unordered
SELECT LOWER(index_name) AS index_name,
       CASE uniqueness WHEN 'UNIQUE' THEN 1 ELSE 0 END AS is_unique
FROM user_indexes
WHERE table_name = 'EVENTS'
  AND (index_name LIKE 'IX%' OR index_name LIKE 'UX%');

--    Columns in key order. A function-based index lists a hidden SYS_NC... column here
--    (the expression is in USER_IND_EXPRESSIONS), so the plain indexes are picked by name.
-- check: index_columns
SELECT LOWER(index_name) AS index_name, column_position AS position, LOWER(column_name) AS column_name
FROM user_ind_columns
WHERE table_name = 'EVENTS'
  AND index_name IN ('IX_EVENTS_USER_TIME', 'IX_EVENTS_USER_COVER', 'UX_EVENTS_EXTERNAL_REF')
ORDER BY index_name, column_position;

-- 8. Reading plans. EXPLAIN PLAN shows the plan the optimizer WOULD use, with estimated
--    rows. To see what really happened, run the query with the GATHER_PLAN_STATISTICS
--    hint and read the cursor's plan with DBMS_XPLAN.DISPLAY_CURSOR: 'ALLSTATS LAST'
--    puts estimated rows (E-Rows) next to actual rows (A-Rows); a big gap means stale
--    statistics. (DISPLAY_CURSOR needs SELECT on V$SQL_PLAN and friends; in SQL*Plus run
--    SET SERVEROUTPUT OFF first, or it shows the plan of the DBMS_OUTPUT call instead.)
SELECT /*+ GATHER_PLAN_STATISTICS */ e.user_id, COUNT(*)
FROM events e
WHERE e.user_id BETWEEN 40 AND 45 AND e.created_at >= DATE '2025-01-01'
GROUP BY e.user_id;

-- show: plan_analyze
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY_CURSOR(NULL, NULL, 'ALLSTATS LAST'));
