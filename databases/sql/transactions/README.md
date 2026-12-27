# Transactions: COMMIT, ROLLBACK, savepoints, isolation levels and locks

Author: Animesh Kumar Dubey

A transaction is a group of statements that the database treats as one unit. It is
**atomic** (all of it happens or none of it), **consistent** (constraints hold at the end),
**isolated** (other sessions do not see it half done) and **durable** (once committed, it
survives a crash): ACID. This lesson moves money between two accounts, shows what `COMMIT`,
`ROLLBACK` and savepoints do, then opens a **second session** to show what one connection
can see of another's uncommitted and committed work at each isolation level, and how row locks
are taken and refused, without anything ever waiting.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | two small tables made by the scripts, `accounts` (with `CHECK (balance >= 0)`) and `jobs`; two connections (`-- session: b`) |
| Checked results | [`expected.json`](expected.json), identical on all four databases |

## How it works

**Starting and ending a transaction.** PostgreSQL, MySQL and SQL Server run in autocommit
mode: each statement is its own transaction unless you open one (`BEGIN`, `START TRANSACTION`,
`BEGIN TRANSACTION`). Oracle's SQL*Plus does not autocommit: the first DML statement opens
a transaction that lasts until `COMMIT` or `ROLLBACK`, and DDL commits implicitly.

**When a statement fails inside a transaction** the databases split in two:

| | PostgreSQL | MySQL, Oracle, SQL Server (default) |
|---|---|---|
| The failed statement | undone | undone |
| Earlier statements of the transaction | kept, but the transaction is **aborted**: every further statement fails until `ROLLBACK` (or `ROLLBACK TO SAVEPOINT`) | kept, and the transaction **stays open** |
| A `COMMIT` now | rolls back | **commits the half-done work** |

So in MySQL, Oracle and SQL Server the application must roll back on error itself (SQL
Server: `SET XACT_ABORT ON` makes a run-time error roll back the whole transaction; a `RAISERROR` outside `TRY` does not). The lesson's
failed transfer credits Ben 5 000 and then fails to debit Asha; the `half_a_transfer` output
of `make run` shows the credit still sitting in the open transaction.

**Savepoints** mark a point inside a transaction: `ROLLBACK TO SAVEPOINT` undoes only the work
after it, and the transaction continues. In PostgreSQL it is also the way to recover from an
error without losing the whole transaction.

**Visibility.** Two connections, `a` and `b`. While `a` has updated Asha's balance from 600 to
550 but not committed, `b` still reads 600, and does not wait. After `a` commits, `b` reads
550. All four databases behave like this here, but for different reasons: PostgreSQL, MySQL
(InnoDB) and Oracle keep old row versions and give readers the last committed one; SQL Server
by default **locks** instead, so `b` would wait for `a`. The SQL Server script switches on
`READ_COMMITTED_SNAPSHOT` (row versions, like the others) and then proves the default
behaviour with a `READCOMMITTEDLOCK` read that fails at once under `SET LOCK_TIMEOUT 0`.

**Isolation levels** decide what a transaction sees of other transactions' commits:

| Read the same row twice while another session commits a change in between | first read | second read |
|---|---|---|
| READ COMMITTED (each statement gets a fresh snapshot) | 550 | **600** (non-repeatable read) |
| REPEATABLE READ / SNAPSHOT / Oracle SERIALIZABLE (one snapshot per transaction) | 600 | **600** |

**Row locks.** `SELECT ... FOR UPDATE` (SQL Server: `WITH (UPDLOCK)`) locks the rows it reads
until the transaction ends. A second session that wants the same row normally **waits**.
`NOWAIT` (SQL Server: `SET LOCK_TIMEOUT 0`) turns the wait into an immediate error, and
`SKIP LOCKED` (SQL Server: `READPAST`) returns the rows that are free. That last one is how a
table becomes a job queue: many workers each claim "the first queued job that nobody holds".

## Deadlocks

A deadlock is two transactions each waiting for a lock the other holds: `a` locks account 1
and wants account 2, `b` locked account 2 and wants account 1. Neither can go on, so the
database must kill one. The lesson does not create one (its statements never wait), but every
application with concurrent writers meets them:

| | PostgreSQL | MySQL (InnoDB) | Oracle | SQL Server |
|---|---|---|---|---|
| Detection | a session that has waited `deadlock_timeout` (1 s) checks for a cycle | immediately on each lock wait (`innodb_deadlock_detect`, on by default) | automatically, within a few seconds | lock monitor thread, every 5 s (more often after it finds one) |
| Victim | usually the session whose check found the cycle (hard to predict) | the "smaller" transaction (fewer rows changed / locks held) | the session whose statement detected it | lowest `DEADLOCK_PRIORITY`, then the cheapest to roll back |
| What is rolled back | the whole transaction, error 40P01 | the whole transaction, error 1213 | **only the statement**, ORA-00060; the session must still roll back | the whole transaction, error 1205 |
| Where to look | server log | `SHOW ENGINE INNODB STATUS` (latest deadlock), `innodb_print_all_deadlocks` | trace file and alert log | `system_health` Extended Events session (`xml_deadlock_report`) |

How to avoid them:

- **Lock in a consistent order.** If every transfer updates the lower `account_id` first, two
  transfers between the same accounts queue up instead of crossing.
- Keep transactions short, and never wait for user input inside one.
- Lock what you will change up front (`SELECT ... FOR UPDATE` of all the rows), and index the
  `WHERE` columns of updates so they lock only the rows they change.
- Treat deadlock errors (and PostgreSQL's serialization error 40001) as "retry the whole
  transaction", not as bugs to log and ignore.

## Syntax side by side

| | PostgreSQL 17 | MySQL 8.4 | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| Start | `BEGIN` / `START TRANSACTION` | `START TRANSACTION` / `BEGIN` | implicit (first DML); `SET TRANSACTION` to set options | `BEGIN TRANSACTION` |
| End | `COMMIT` / `ROLLBACK` | `COMMIT` / `ROLLBACK` | `COMMIT` / `ROLLBACK` | `COMMIT TRANSACTION` / `ROLLBACK TRANSACTION` |
| Default mode | autocommit | autocommit (`autocommit = 1`) | no autocommit; DDL commits | autocommit |
| Savepoint | `SAVEPOINT s` / `ROLLBACK TO SAVEPOINT s` | same | same | `SAVE TRANSACTION s` / `ROLLBACK TRANSACTION s` |
| Error inside a transaction | aborts the transaction | undoes the statement only | undoes the statement only | undoes the statement only (`XACT_ABORT ON`: whole transaction) |
| Default isolation | READ COMMITTED | **REPEATABLE READ** | READ COMMITTED | READ COMMITTED, **locking** (RCSI off) |
| READ UNCOMMITTED | accepted, acts as READ COMMITTED | real dirty reads | not available | real dirty reads (also `WITH (NOLOCK)`) |
| REPEATABLE READ | one snapshot per transaction (no phantoms either) | snapshot for plain `SELECT`; locking reads and `UPDATE` see the latest rows | not available | shared locks held to the end (writers wait) |
| SERIALIZABLE | true serializable (SSI), may fail with 40001 | REPEATABLE READ plus every `SELECT` takes shared locks | snapshot isolation, ORA-08177 on conflicting updates | range locks |
| Snapshot reads | REPEATABLE READ | REPEATABLE READ | SERIALIZABLE or `SET TRANSACTION READ ONLY` | `SNAPSHOT` (needs `ALLOW_SNAPSHOT_ISOLATION ON`); RCSI for READ COMMITTED |
| Set the level | `BEGIN ISOLATION LEVEL ...` | `SET TRANSACTION ISOLATION LEVEL ...` (next transaction) | `SET TRANSACTION ISOLATION LEVEL ...` (first statement) | `SET TRANSACTION ISOLATION LEVEL ...` (session) |
| Lock rows | `FOR UPDATE` | `FOR UPDATE` | `FOR UPDATE` | `WITH (UPDLOCK, ROWLOCK)` |
| Fail instead of waiting | `FOR UPDATE NOWAIT`; `SET lock_timeout` | `FOR UPDATE NOWAIT`; `innodb_lock_wait_timeout` (50 s) | `FOR UPDATE NOWAIT` / `WAIT n` | `SET LOCK_TIMEOUT 0` or `WITH (NOWAIT)` |
| Skip locked rows | `FOR UPDATE SKIP LOCKED` | `FOR UPDATE SKIP LOCKED` | `FOR UPDATE SKIP LOCKED` (with `FETCH FIRST n ROWS ONLY` only from 23.26.4; `ROWNUM = 1` can return nothing) | `WITH (UPDLOCK, READPAST)` |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/transactions DB=postgresql      # or mysql, oracle, sqlserver
make check LESSON=sql/transactions                  # compare all four with expected.json
```

The runner opens the second connection for the `-- session: b` parts. To follow the lesson by
hand, open two client windows and run each `b` block in the second one at the point where it
appears.

## When to use it

- Any change that touches more than one row or table and must not be seen or kept half done:
  transfers, orders with their items, moving a job from queued to running.
- READ COMMITTED for most OLTP work; a snapshot level (REPEATABLE READ, SNAPSHOT, Oracle
  SERIALIZABLE or READ ONLY) for reports that must add up across several queries.
- `SELECT ... FOR UPDATE` for read-decide-write logic; `SKIP LOCKED` / `READPAST` for queues;
  `NOWAIT` when the caller would rather retry later than block.
- On SQL Server, turn on READ_COMMITTED_SNAPSHOT for new applications unless you know you need
  locking reads; it removes most reader/writer blocking.

## Common mistakes

- Committing after an error in MySQL, Oracle or SQL Server: the statements before the error
  are committed. Roll back on every error (or `SET XACT_ABORT ON` in SQL Server).
- Forgetting `COMMIT` in Oracle (or with autocommit off): other sessions never see the change,
  and its row locks block them until the session ends.
- Long transactions: they hold locks, keep old row versions alive (undo, MVCC bloat) and make
  deadlocks likely.
- Assuming the same isolation level name means the same thing everywhere: REPEATABLE READ is
  a snapshot in PostgreSQL and MySQL but locking in SQL Server, and Oracle's SERIALIZABLE is
  snapshot isolation.
- `WITH (NOLOCK)` as a "speed-up" in SQL Server: it reads uncommitted and even half-moved rows.
- `SELECT ... FOR UPDATE` without `NOWAIT` or a timeout in code that must stay responsive.
- Updating rows in a different order in different code paths: the classic deadlock.
