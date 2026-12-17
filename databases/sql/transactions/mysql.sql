-- Transactions: COMMIT, ROLLBACK, savepoints, isolation levels and row locks (MySQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/transactions DB=mysql   (from databases/)
-- By hand: mysql db < ../seed/mysql.sql; mysql db < mysql.sql. The "-- session: b"
-- parts are a SECOND connection: to follow them by hand, open a second mysql client
-- and run each b block there at the point where it appears.
--
-- A transaction groups statements into one unit that either happens completely
-- (COMMIT) or not at all (ROLLBACK), and that other sessions see either completely or
-- not at all. The mysql client (and this runner) runs with autocommit = 1: every
-- statement outside START TRANSACTION ... COMMIT is its own transaction. Transactions
-- need a transactional engine: InnoDB, the default (MyISAM ignores them). InnoDB plain
-- SELECTs are consistent reads that never wait for writers, and nothing in this script
-- waits for a lock: where a lock is held, the other session uses NOWAIT or SKIP LOCKED.

CREATE TABLE accounts (
    account_id INTEGER PRIMARY KEY,
    owner      VARCHAR(20) NOT NULL,
    balance    NUMERIC(10,2) NOT NULL,
    CONSTRAINT ck_accounts_balance CHECK (balance >= 0)
);
INSERT INTO accounts VALUES (1, 'Asha', 1000), (2, 'Ben', 500);

CREATE TABLE jobs (job_id INTEGER PRIMARY KEY, status VARCHAR(10) NOT NULL);
INSERT INTO jobs VALUES (1, 'queued'), (2, 'queued'), (3, 'queued'), (4, 'queued');

-- MySQL's default isolation level is REPEATABLE READ, stricter than the READ COMMITTED
-- default of PostgreSQL, Oracle and SQL Server. Shown, not checked: a server setting.
-- show: default_isolation
SELECT @@transaction_isolation;

-- 1. An atomic transfer: both updates or neither. START TRANSACTION (or BEGIN) opens the
--    transaction, COMMIT makes it permanent and visible to everyone.
START TRANSACTION;
UPDATE accounts SET balance = balance - 300 WHERE account_id = 1;
UPDATE accounts SET balance = balance + 300 WHERE account_id = 2;
COMMIT;

-- check: after_transfer
SELECT account_id, balance FROM accounts ORDER BY account_id;

-- 2. ROLLBACK undoes everything since START TRANSACTION. Inside the transaction a
--    connection sees its own uncommitted change; after ROLLBACK it is gone.
START TRANSACTION;
UPDATE accounts SET balance = 0 WHERE account_id = 1;

-- check: own_uncommitted_change
SELECT balance FROM accounts WHERE account_id = 1;

ROLLBACK;

-- check: after_rollback
SELECT balance FROM accounts WHERE account_id = 1;

-- 3. A failed transfer. The credit succeeds, the debit breaks the CHECK constraint.
--    MySQL undoes only the FAILED STATEMENT; the transaction stays open and still holds
--    the credit. A COMMIT now would save half a transfer, so the application must
--    ROLLBACK on any error. (PostgreSQL instead aborts the whole transaction.)
START TRANSACTION;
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
START TRANSACTION;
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
START TRANSACTION;
UPDATE accounts SET balance = balance - 50 WHERE account_id = 1;

-- session: b
-- The second connection does not see the uncommitted change and does not wait:
-- InnoDB reads the last committed version from the undo log. (Only READ UNCOMMITTED
-- would show the uncommitted 550, a "dirty read"; MySQL and SQL Server really offer
-- it, PostgreSQL treats it as READ COMMITTED and Oracle does not have it.)
-- check: b_before_commit
SELECT balance FROM accounts WHERE account_id = 1;

-- session: a
COMMIT;

-- session: b
-- check: b_after_commit
SELECT balance FROM accounts WHERE account_id = 1;

-- 6. READ COMMITTED inside a longer transaction: every statement takes a new snapshot,
--    so reading the same row twice can give two answers (a "non-repeatable read").
--    SET TRANSACTION without SESSION or GLOBAL applies to the NEXT transaction only.
SET TRANSACTION ISOLATION LEVEL READ COMMITTED;
START TRANSACTION;
-- check: read_committed_first_read
SELECT balance FROM accounts WHERE account_id = 1;

-- session: a
UPDATE accounts SET balance = balance + 50 WHERE account_id = 1;

-- session: b
-- check: read_committed_second_read
SELECT balance FROM accounts WHERE account_id = 1;
COMMIT;

-- 7. REPEATABLE READ (MySQL's default): the snapshot is taken at the first read and
--    kept for the whole transaction, so the second read repeats the first even though
--    the other connection committed a change in between. Caveat: this holds for plain SELECTs.
--    UPDATE, DELETE and SELECT ... FOR UPDATE in InnoDB read the LATEST committed row,
--    not the snapshot, so a transaction can see different values in a SELECT and an
--    UPDATE of the same row.
SET TRANSACTION ISOLATION LEVEL REPEATABLE READ;
START TRANSACTION;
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
START TRANSACTION;
-- check: a_locks_job_1
SELECT job_id FROM jobs WHERE job_id = 1 FOR UPDATE;

-- session: b
-- Without NOWAIT session b would WAIT here, up to innodb_lock_wait_timeout (50 s by
-- default) and then fail with error 1205. NOWAIT (8.0.1+) fails at once with error
-- 3572 instead, which the application can catch and retry later.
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
