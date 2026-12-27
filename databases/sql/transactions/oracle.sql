-- Transactions: COMMIT, ROLLBACK, savepoints, isolation levels and row locks (Oracle)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/transactions DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../seed/oracle.sql, then @oracle.sql.
-- The "-- session: b" parts are a SECOND connection: to follow them by hand, open a
-- second SQL*Plus window and run each b block there at the point where it appears.
--
-- A transaction groups statements into one unit that either happens completely
-- (COMMIT) or not at all (ROLLBACK), and that other sessions see either completely or
-- not at all. Oracle has no BEGIN TRANSACTION: a transaction starts IMPLICITLY with the
-- first DML statement (INSERT, UPDATE, DELETE, MERGE, SELECT ... FOR UPDATE) and lasts
-- until COMMIT or ROLLBACK. SQL*Plus does not autocommit (SET AUTOCOMMIT is OFF by
-- default), and neither does this runner. DDL is different: CREATE, ALTER and DROP
-- commit the open transaction before and after themselves. Readers never wait for
-- writers (undo-based read consistency), and nothing here waits for a lock: where a
-- lock is held, the other session uses NOWAIT or SKIP LOCKED.

CREATE TABLE accounts (
    account_id INTEGER PRIMARY KEY,
    owner      VARCHAR2(20) NOT NULL,
    balance    NUMBER(10,2) NOT NULL,
    CONSTRAINT ck_accounts_balance CHECK (balance >= 0)
);
INSERT INTO accounts VALUES (1, 'Asha', 1000), (2, 'Ben', 500);

CREATE TABLE jobs (job_id INTEGER PRIMARY KEY, status VARCHAR2(10) NOT NULL);
INSERT INTO jobs VALUES (1, 'queued'), (2, 'queued'), (3, 'queued'), (4, 'queued');
-- Without this COMMIT the second connection would not see the rows at all.
COMMIT;

-- 1. An atomic transfer: both updates or neither. The first UPDATE starts the
--    transaction, COMMIT makes it permanent and visible to everyone.
UPDATE accounts SET balance = balance - 300 WHERE account_id = 1;

-- The isolation level of the open transaction: READ COMMITTED unless SET TRANSACTION
-- said otherwise (bit 28 of v$transaction.flag marks SERIALIZABLE). Shown, not checked.
-- show: default_isolation
SELECT CASE WHEN BITAND(t.flag, POWER(2, 28)) = 0 THEN 'READ COMMITTED' ELSE 'SERIALIZABLE' END AS isolation_level
FROM v$transaction t
JOIN v$session s ON s.taddr = t.addr
WHERE s.sid = SYS_CONTEXT('USERENV', 'SID');

UPDATE accounts SET balance = balance + 300 WHERE account_id = 2;
COMMIT;

-- check: after_transfer
SELECT account_id, balance FROM accounts ORDER BY account_id;

-- 2. ROLLBACK undoes everything since the last COMMIT. Inside the transaction a
--    connection sees its own uncommitted change; after ROLLBACK it is gone.
UPDATE accounts SET balance = 0 WHERE account_id = 1;

-- check: own_uncommitted_change
SELECT balance FROM accounts WHERE account_id = 1;

ROLLBACK;

-- check: after_rollback
SELECT balance FROM accounts WHERE account_id = 1;

-- 3. A failed transfer. The credit succeeds, the debit breaks the CHECK constraint
--    (ORA-02290). Oracle undoes only the FAILED STATEMENT (statement-level rollback);
--    the transaction stays open and still holds the credit. A COMMIT now would save
--    half a transfer, so the application must ROLLBACK on any error.
--    (PostgreSQL instead aborts the whole transaction.)
UPDATE accounts SET balance = balance + 5000 WHERE account_id = 2;
-- expect-error
UPDATE accounts SET balance = balance - 5000 WHERE account_id = 1;

-- show: half_a_transfer
SELECT account_id, balance FROM accounts ORDER BY account_id;

ROLLBACK;

-- check: after_failed_transfer
SELECT account_id, balance FROM accounts ORDER BY account_id;

-- 4. Savepoints: a named point inside a transaction to roll back to, without losing
--    the work before it. Here the risky step fails and only it is undone.
UPDATE accounts SET balance = balance - 100 WHERE account_id = 1;
SAVEPOINT before_risky_step;
-- expect-error
UPDATE accounts SET balance = balance - 5000 WHERE account_id = 1;
ROLLBACK TO SAVEPOINT before_risky_step;
UPDATE accounts SET balance = balance + 100 WHERE account_id = 2;
COMMIT;

-- check: after_savepoint
SELECT account_id, balance FROM accounts ORDER BY account_id;

-- 5. Visibility between sessions. Session a changes a row and does not commit yet.
UPDATE accounts SET balance = balance - 50 WHERE account_id = 1;

-- session: b
-- The second connection does not see the uncommitted change and does not wait: Oracle
-- rebuilds the last committed version from undo. Oracle has no READ UNCOMMITTED at
-- all; dirty reads are impossible.
-- check: b_before_commit
SELECT balance FROM accounts WHERE account_id = 1;

-- session: a
COMMIT;

-- session: b
-- check: b_after_commit
SELECT balance FROM accounts WHERE account_id = 1;

-- 6. READ COMMITTED (the default) inside a longer transaction: every statement sees
--    the data committed before IT started, so reading the same row twice can give two
--    answers (a "non-repeatable read"). SET TRANSACTION must be the first statement of
--    the transaction; it starts one.
SET TRANSACTION ISOLATION LEVEL READ COMMITTED;
-- check: read_committed_first_read
SELECT balance FROM accounts WHERE account_id = 1;

-- session: a
UPDATE accounts SET balance = balance + 50 WHERE account_id = 1;
COMMIT;

-- session: b
-- check: read_committed_second_read
SELECT balance FROM accounts WHERE account_id = 1;
COMMIT;

-- 7. Oracle has no REPEATABLE READ. Its SERIALIZABLE level gives every query of the
--    transaction the snapshot of the moment the transaction began, so the second read
--    repeats the first even though the other connection committed a change in between.
--    (SET TRANSACTION READ ONLY gives the same snapshot for a read-only report. A
--    SERIALIZABLE transaction that tries to UPDATE a row changed since its snapshot
--    fails with ORA-08177 "can't serialize access".)
SET TRANSACTION ISOLATION LEVEL SERIALIZABLE;
-- check: snapshot_first_read
SELECT balance FROM accounts WHERE account_id = 1;

-- session: a
UPDATE accounts SET balance = balance - 100 WHERE account_id = 1;
COMMIT;

-- session: b
-- check: snapshot_second_read
SELECT balance FROM accounts WHERE account_id = 1;
COMMIT;

-- A new transaction gets a new snapshot.
-- check: snapshot_after_commit
SELECT balance FROM accounts WHERE account_id = 1;

-- 8. Row locks. SELECT ... FOR UPDATE locks the rows it returns until the transaction
--    ends, so nobody else can change or lock them: the base of "read, decide, write".
-- session: a
-- check: a_locks_job_1
SELECT job_id FROM jobs WHERE job_id = 1 FOR UPDATE;

-- session: b
-- Without NOWAIT the second connection would WAIT here until a commits, with no
-- timeout at all. NOWAIT fails at once with ORA-00054 "resource busy"; FOR UPDATE
-- WAIT 3 would wait at most 3 seconds.
-- expect-error
SELECT job_id FROM jobs WHERE job_id = 1 FOR UPDATE NOWAIT;

-- SKIP LOCKED silently leaves out the locked rows: the classic job queue. ROWNUM = 1 is
-- applied BEFORE the locked rows are skipped (it would pick job 1 and then skip it,
-- returning nothing). From 26ai (23.26, the container's version) a worker takes one job with
-- ORDER BY job_id FETCH FIRST 1 ROW ONLY FOR UPDATE SKIP LOCKED, which returns job 2 here.
-- Older versions refuse FETCH FIRST with FOR UPDATE: there a worker opens a cursor with
-- FOR UPDATE SKIP LOCKED in PL/SQL and fetches one row.
-- check: b_skips_locked_rows
SELECT job_id FROM jobs WHERE status = 'queued' ORDER BY job_id FOR UPDATE SKIP LOCKED;

-- That SELECT locked jobs 2 to 4 in b's own (implicit) transaction: release them.
ROLLBACK;

-- session: a
UPDATE jobs SET status = 'running' WHERE job_id = 1;
COMMIT;

-- check: final_state
SELECT a.account_id, a.balance, j.status
FROM accounts a
JOIN jobs j ON j.job_id = a.account_id
ORDER BY a.account_id;
