-- Transactions: COMMIT, ROLLBACK, savepoints, isolation levels and row locks (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/transactions DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../seed/sqlserver.sql,sqlserver.sql. The "-- session: b"
-- parts are a SECOND connection: to follow them by hand, open a second sqlcmd or SSMS
-- window and run each b block there at the point where it appears.
--
-- A transaction groups statements into one unit that either happens completely
-- (COMMIT) or not at all (ROLLBACK), and that other sessions see either completely or
-- not at all. SQL Server runs in AUTOCOMMIT mode by default: every statement is its own
-- transaction unless BEGIN TRANSACTION opens an explicit one (SET IMPLICIT_TRANSACTIONS
-- ON would make it behave like Oracle). Unlike the other three, SQL Server's default
-- READ COMMITTED uses LOCKS, not row versions: a reader WAITS for a writer's
-- uncommitted change. Nothing in this script waits: lock waits are turned into
-- immediate errors with SET LOCK_TIMEOUT 0, or skipped with READPAST.
-- This file is deliberately one batch (no GO), so a transaction can span the steps.

CREATE TABLE accounts (
    account_id INTEGER PRIMARY KEY,
    owner      VARCHAR(20) NOT NULL,
    balance    NUMERIC(10,2) NOT NULL,
    CONSTRAINT ck_accounts_balance CHECK (balance >= 0)
);
INSERT INTO accounts VALUES (1, 'Asha', 1000), (2, 'Ben', 500);

CREATE TABLE jobs (job_id INTEGER PRIMARY KEY, status VARCHAR(10) NOT NULL);
INSERT INTO jobs VALUES (1, 'queued'), (2, 'queued'), (3, 'queued'), (4, 'queued');

-- The session's isolation level (READ COMMITTED) and the two database options that
-- decide how readers behave. Both are OFF in a new database: plain locking
-- READ COMMITTED. Shown, not checked: they are settings.
-- show: default_isolation
SELECT CASE s.transaction_isolation_level
           WHEN 1 THEN 'READ UNCOMMITTED' WHEN 2 THEN 'READ COMMITTED'
           WHEN 3 THEN 'REPEATABLE READ'  WHEN 4 THEN 'SERIALIZABLE'
           WHEN 5 THEN 'SNAPSHOT' END AS isolation_level,
       d.is_read_committed_snapshot_on,
       d.snapshot_isolation_state_desc
FROM sys.dm_exec_sessions s
CROSS JOIN sys.databases d
WHERE s.session_id = @@SPID AND d.name = DB_NAME();

-- Turn on row versioning for this lesson database, as most new applications should:
--   READ_COMMITTED_SNAPSHOT (RCSI): READ COMMITTED reads the last committed version
--     instead of waiting for locks, like PostgreSQL and Oracle. It can only be switched
--     while no other connection uses the database, so do it before session b exists.
--   ALLOW_SNAPSHOT_ISOLATION: makes the SNAPSHOT isolation level available (step 7).
-- (Azure SQL Database has both ON by default; SQL Server on-premises has both OFF.)
ALTER DATABASE CURRENT SET READ_COMMITTED_SNAPSHOT ON;
ALTER DATABASE CURRENT SET ALLOW_SNAPSHOT_ISOLATION ON;

-- 1. An atomic transfer: both updates or neither. BEGIN TRANSACTION (BEGIN TRAN) opens
--    the transaction, COMMIT TRANSACTION makes it permanent and visible to everyone.
BEGIN TRANSACTION;
UPDATE accounts SET balance = balance - 300 WHERE account_id = 1;
UPDATE accounts SET balance = balance + 300 WHERE account_id = 2;
COMMIT TRANSACTION;

-- check: after_transfer
SELECT account_id, balance FROM accounts ORDER BY account_id;

-- 2. ROLLBACK undoes everything since BEGIN TRANSACTION. Inside the transaction a
--    connection sees its own uncommitted change; after ROLLBACK it is gone.
BEGIN TRANSACTION;
UPDATE accounts SET balance = 0 WHERE account_id = 1;

-- check: own_uncommitted_change
SELECT balance FROM accounts WHERE account_id = 1;

ROLLBACK TRANSACTION;

-- check: after_rollback
SELECT balance FROM accounts WHERE account_id = 1;

-- 3. A failed transfer. The credit succeeds, the debit breaks the CHECK constraint
--    (error 547). By default (SET XACT_ABORT OFF) SQL Server undoes only the FAILED
--    STATEMENT; the transaction stays open and still holds the credit. A COMMIT now
--    would save half a transfer. Real code uses SET XACT_ABORT ON (any error rolls
--    back the whole transaction) and/or BEGIN TRY ... BEGIN CATCH ... ROLLBACK.
BEGIN TRANSACTION;
UPDATE accounts SET balance = balance + 5000 WHERE account_id = 2;
-- expect-error
UPDATE accounts SET balance = balance - 5000 WHERE account_id = 1;

-- show: half_a_transfer
SELECT account_id, balance FROM accounts ORDER BY account_id;

ROLLBACK TRANSACTION;

-- check: after_failed_transfer
SELECT account_id, balance FROM accounts ORDER BY account_id;

-- 4. Savepoints: a named point inside a transaction to roll back to, without losing
--    the work before it. T-SQL spells them SAVE TRANSACTION name and
--    ROLLBACK TRANSACTION name. Here the risky step fails and only it is undone.
BEGIN TRANSACTION;
UPDATE accounts SET balance = balance - 100 WHERE account_id = 1;
SAVE TRANSACTION before_risky_step;
-- expect-error
UPDATE accounts SET balance = balance - 5000 WHERE account_id = 1;
ROLLBACK TRANSACTION before_risky_step;
UPDATE accounts SET balance = balance + 100 WHERE account_id = 2;
COMMIT TRANSACTION;

-- check: after_savepoint
SELECT account_id, balance FROM accounts ORDER BY account_id;

-- 5. Visibility between sessions. Session a changes a row and does not commit yet.
BEGIN TRANSACTION;
UPDATE accounts SET balance = balance - 50 WHERE account_id = 1;

-- session: b
-- With RCSI on, the second connection reads the last committed version: it does not
-- see the uncommitted change and does not wait.
-- check: b_before_commit
SELECT balance FROM accounts WHERE account_id = 1;

-- What the DEFAULT (RCSI off) would have done: a locking read. The READCOMMITTEDLOCK
-- hint asks for exactly that, and it needs a shared lock on the row that a holds
-- exclusively. With LOCK_TIMEOUT 0 the wait becomes error 1222 at once; with the
-- default (-1) the SELECT would hang until a commits.
SET LOCK_TIMEOUT 0;
-- expect-error
SELECT balance FROM accounts WITH (READCOMMITTEDLOCK) WHERE account_id = 1;
SET LOCK_TIMEOUT -1;

-- (WITH (NOLOCK), or READ UNCOMMITTED, would instead return the uncommitted 550: a
-- dirty read of a change that may still be rolled back.)

-- session: a
COMMIT TRANSACTION;

-- session: b
-- check: b_after_commit
SELECT balance FROM accounts WHERE account_id = 1;

-- 6. READ COMMITTED inside a longer transaction: every statement sees the data
--    committed before IT started, so reading the same row twice can give two answers
--    (a "non-repeatable read").
SET TRANSACTION ISOLATION LEVEL READ COMMITTED;
BEGIN TRANSACTION;
-- check: read_committed_first_read
SELECT balance FROM accounts WHERE account_id = 1;

-- session: a
UPDATE accounts SET balance = balance + 50 WHERE account_id = 1;

-- session: b
-- check: read_committed_second_read
SELECT balance FROM accounts WHERE account_id = 1;
COMMIT TRANSACTION;

-- 7. SNAPSHOT isolation: the transaction reads the versions committed before its first
--    read, so the second read repeats the first even though the other connection
--    committed a change in between, and it takes no shared locks, so the writer does
--    not wait. (REPEATABLE READ also exists in SQL Server, but it works with shared
--    locks held to the end of the transaction: the UPDATE in a would then WAIT.
--    A SNAPSHOT transaction that updates a row changed since its snapshot fails with
--    error 3960, an update conflict.)
SET TRANSACTION ISOLATION LEVEL SNAPSHOT;
BEGIN TRANSACTION;
-- check: snapshot_first_read
SELECT balance FROM accounts WHERE account_id = 1;

-- session: a
UPDATE accounts SET balance = balance - 100 WHERE account_id = 1;

-- session: b
-- check: snapshot_second_read
SELECT balance FROM accounts WHERE account_id = 1;
COMMIT TRANSACTION;
SET TRANSACTION ISOLATION LEVEL READ COMMITTED;

-- A new transaction gets a new snapshot.
-- check: snapshot_after_commit
SELECT balance FROM accounts WHERE account_id = 1;

-- 8. Row locks. SQL Server has no FOR UPDATE clause on SELECT; the table hint UPDLOCK
--    takes update locks on the rows read, held until the transaction ends, so nobody
--    else can change or lock them (ROWLOCK asks for row-level locks).
-- session: a
BEGIN TRANSACTION;
-- check: a_locks_job_1
SELECT job_id FROM jobs WITH (UPDLOCK, ROWLOCK) WHERE job_id = 1;

-- session: b
-- The second connection wants the same lock. Without a timeout it would WAIT until a
-- commits; LOCK_TIMEOUT 0 (or the NOWAIT table hint) turns that into error 1222 at once.
SET LOCK_TIMEOUT 0;
-- expect-error
SELECT job_id FROM jobs WITH (UPDLOCK, ROWLOCK) WHERE job_id = 1;

-- READPAST skips rows locked by others instead of waiting: SQL Server's SKIP LOCKED.
-- The job queue worker writes:
--   SELECT TOP (1) job_id FROM jobs WITH (UPDLOCK, READPAST, ROWLOCK)
--   WHERE status = 'queued' ORDER BY job_id;
-- check: b_skips_locked_rows
SELECT job_id FROM jobs WITH (UPDLOCK, READPAST, ROWLOCK) WHERE status = 'queued' ORDER BY job_id;
SET LOCK_TIMEOUT -1;

-- session: a
UPDATE jobs SET status = 'running' WHERE job_id = 1;
COMMIT TRANSACTION;

-- check: final_state
SELECT a.account_id, a.balance, j.status
FROM accounts a
JOIN jobs j ON j.job_id = a.account_id
ORDER BY a.account_id;
