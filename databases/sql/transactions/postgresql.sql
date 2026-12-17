-- Transactions: COMMIT, ROLLBACK, savepoints, isolation levels and row locks (PostgreSQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/transactions DB=postgresql   (from databases/)
-- By hand: psql -f ../seed/postgresql.sql -f postgresql.sql in an empty schema. The
-- "-- session: b" parts are a SECOND connection: to follow them by hand, open a second
-- psql window and run each b block there at the point where it appears.
--
-- A transaction groups statements into one unit that either happens completely
-- (COMMIT) or not at all (ROLLBACK), and that other sessions see either completely or
-- not at all. psql (and this runner) is in autocommit mode: every statement outside
-- BEGIN ... COMMIT is its own transaction. PostgreSQL never lets a reader wait for a
-- writer (MVCC: readers see the last committed version of a row), and nothing in this
-- script waits for a lock: where a lock is held, the other session uses NOWAIT or
-- SKIP LOCKED and gets an error or skips the row immediately.

CREATE TABLE accounts (
    account_id INTEGER PRIMARY KEY,
    owner      VARCHAR(20) NOT NULL,
    balance    NUMERIC(10,2) NOT NULL,
    CONSTRAINT ck_accounts_balance CHECK (balance >= 0)
);
INSERT INTO accounts VALUES (1, 'Asha', 1000), (2, 'Ben', 500);

CREATE TABLE jobs (job_id INTEGER PRIMARY KEY, status VARCHAR(10) NOT NULL);
INSERT INTO jobs VALUES (1, 'queued'), (2, 'queued'), (3, 'queued'), (4, 'queued');

-- The default isolation level is READ COMMITTED (each statement sees data committed
-- before it started). Shown, not checked: it is a server setting.
-- show: default_isolation
SHOW transaction_isolation;

-- 1. An atomic transfer: both updates or neither. BEGIN (or START TRANSACTION) opens
--    the transaction, COMMIT makes it permanent and visible to everyone.
BEGIN;
UPDATE accounts SET balance = balance - 300 WHERE account_id = 1;
UPDATE accounts SET balance = balance + 300 WHERE account_id = 2;
COMMIT;

-- check: after_transfer
SELECT account_id, balance FROM accounts ORDER BY account_id;

-- 2. ROLLBACK undoes everything since BEGIN. Inside the transaction the session sees
--    its own uncommitted change; after ROLLBACK it is gone.
BEGIN;
UPDATE accounts SET balance = 0 WHERE account_id = 1;

-- check: own_uncommitted_change
SELECT balance FROM accounts WHERE account_id = 1;

ROLLBACK;

-- check: after_rollback
SELECT balance FROM accounts WHERE account_id = 1;

-- 3. A failed transfer. The credit succeeds, the debit breaks the CHECK constraint.
--    In PostgreSQL an error ABORTS the whole transaction: every later statement fails
--    with "current transaction is aborted" until ROLLBACK, and a COMMIT then rolls back.
--    (MySQL, Oracle and SQL Server only undo the failed statement and keep the credit
--    in the open transaction: there a COMMIT would save half a transfer.)
BEGIN;
UPDATE accounts SET balance = balance + 5000 WHERE account_id = 2;
-- expect-error
UPDATE accounts SET balance = balance - 5000 WHERE account_id = 1;
-- expect-error
SELECT balance FROM accounts WHERE account_id = 2;
ROLLBACK;

-- check: after_failed_transfer
SELECT account_id, balance FROM accounts ORDER BY account_id;

-- 4. Savepoints: a named point inside a transaction to roll back to, without losing
--    the work before it. In PostgreSQL this is also THE way to survive an error inside
--    a transaction: ROLLBACK TO SAVEPOINT clears the aborted state.
BEGIN;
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
BEGIN;
UPDATE accounts SET balance = balance - 50 WHERE account_id = 1;

-- session: b
-- The second connection does not see the uncommitted change (no dirty reads) and
-- does not wait: it reads the last committed version. PostgreSQL has no dirty reads even if you ask
-- for READ UNCOMMITTED (it behaves as READ COMMITTED).
-- check: b_before_commit
SELECT balance FROM accounts WHERE account_id = 1;

-- session: a
COMMIT;

-- session: b
-- check: b_after_commit
SELECT balance FROM accounts WHERE account_id = 1;

-- 6. READ COMMITTED inside a longer transaction: every statement takes a new snapshot,
--    so reading the same row twice can give two answers (a "non-repeatable read").
BEGIN ISOLATION LEVEL READ COMMITTED;
-- check: read_committed_first_read
SELECT balance FROM accounts WHERE account_id = 1;

-- session: a
UPDATE accounts SET balance = balance + 50 WHERE account_id = 1;

-- session: b
-- check: read_committed_second_read
SELECT balance FROM accounts WHERE account_id = 1;
COMMIT;

-- 7. REPEATABLE READ: the snapshot is taken at the first statement and kept for the
--    whole transaction, so the second read repeats the first even though session a
--    committed a change in between. (A session a writing does not wait for b's reads,
--    and b's reads do not wait for a.)
BEGIN ISOLATION LEVEL REPEATABLE READ;
-- check: snapshot_first_read
SELECT balance FROM accounts WHERE account_id = 1;

-- session: a
UPDATE accounts SET balance = balance - 100 WHERE account_id = 1;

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
BEGIN;
-- check: a_locks_job_1
SELECT job_id FROM jobs WHERE job_id = 1 FOR UPDATE;

-- session: b
-- Without NOWAIT session b would WAIT here until a commits (or forever, if a never
-- does). NOWAIT turns the wait into an immediate error (SQLSTATE 55P03), which the
-- application can catch and retry later. (SET lock_timeout = '2s' is the middle way.)
-- expect-error
SELECT job_id FROM jobs WHERE job_id = 1 FOR UPDATE NOWAIT;

-- SKIP LOCKED silently leaves out the locked rows: the classic job queue, where many
-- workers each run "... ORDER BY job_id LIMIT 1 FOR UPDATE SKIP LOCKED" and every
-- worker gets a different job without waiting for the others.
-- check: b_skips_locked_rows
SELECT job_id FROM jobs WHERE status = 'queued' ORDER BY job_id FOR UPDATE SKIP LOCKED;

-- session: a
UPDATE jobs SET status = 'running' WHERE job_id = 1;
COMMIT;

-- check: final_state
SELECT a.account_id, a.balance, j.status
FROM accounts a
JOIN jobs j ON j.job_id = a.account_id
ORDER BY a.account_id;
