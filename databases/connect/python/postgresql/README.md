# Connecting to PostgreSQL from Python (psycopg 3, psycopg_pool, SQLAlchemy Core)

Author: Animesh Kumar Dubey

An application talks to PostgreSQL through a driver: it opens a connection (a TCP session
and a server process), sends SQL with the values kept apart from the text, reads rows back,
and decides where each transaction starts and ends. This lesson walks through that life
cycle with psycopg 3, the current PostgreSQL driver for Python, then adds a pool
(psycopg_pool) and a short look at SQLAlchemy Core. Everything lives in the schema
`t_connect_python`; the lesson drops and recreates its table on every run.

| File | What it shows |
|---|---|
| [`postgresql.py`](postgresql.py) | settings from environment variables, `with` blocks, `%s` parameters versus string formatting, `class_row` into a dataclass, an all-or-nothing batch, `UniqueViolation` (SQLSTATE 23505) and the aborted-transaction state, `ConnectionPool` sizing and `PoolTimeout`, SQLAlchemy Core with bound parameters |

## How it works

1. **Connect.** `settings()` reads `PG_HOST`, `PG_PORT`, `PG_USER`, `PG_PASSWORD` and
   `PG_DATABASE` (defaults: the Docker container from `databases/docker-compose.yml`), and
   `psycopg.conninfo.make_conninfo` turns them into a conninfo string. The password never
   goes into a log line: `safe_url()` masks it.
2. **`with psycopg.connect(...) as conn`.** Leaving the block commits if no exception was
   raised, rolls back otherwise, and closes the connection. psycopg opens a transaction on
   the first statement (autocommit is off), so a block that only reads still ends one.
3. **Parameters.** `cur.execute("... WHERE title = %s", (title,))` sends the text and the
   value separately (the server binds them), so `x' OR '1'='1` is just a strange title. The
   lesson builds the same query with an f-string and shows it returns every row.
4. **Rows into objects.** `conn.cursor(row_factory=class_row(Book))` builds a `Book`
   dataclass per row; `NUMERIC` arrives as `Decimal`, so 45.00 stays exact.
5. **Transactions.** `with conn.transaction():` wraps a batch; a duplicate in the middle rolls
   the whole batch back. The block commits only if no transaction was open before it. Any
   earlier statement, even a `SELECT`, opens one; then the block is a savepoint and
   `conn.commit()` is still needed. The identity values it used are not given back, so ids have a gap.
6. **Errors.** `psycopg.errors.UniqueViolation` (SQLSTATE `23505`) carries the constraint
   name in `e.diag.constraint_name`. After any error PostgreSQL refuses every further
   statement in that transaction with `InFailedSqlTransaction` (25P02) until you roll back.
7. **Pool.** `psycopg_pool.ConnectionPool(min_size=1, max_size=2, timeout=...)` keeps
   connections open between requests. `pool.open(wait=True)` waits for the first connection, so
   a wrong password fails at startup; without it the pool connects in the background, logs the
   error, and the first request gets a `PoolTimeout`. `pool.connection()` lends one and takes it back at the
   end of the block. Asking for a third while two are lent waits `timeout` seconds and raises
   `PoolTimeout`.
8. **SQLAlchemy Core.** `URL.create("postgresql+psycopg", ...)` builds an engine on top of
   psycopg; a `select()` compiles to SQL with `%(year_1)s` placeholders and the values travel
   separately, exactly as in step 3.

## Comparison with the other databases

| Topic | PostgreSQL (psycopg) | MySQL (PyMySQL) | Oracle (oracledb) | SQL Server (pymssql) |
|---|---|---|---|---|
| placeholder | `%s` or `%(name)s` | `%s` or `%(name)s` | `:name` or `:1` | `%s` or `%(name)s` |
| `with conn:` on exit | commit or rollback, then close | close only (no commit) | close only | close only |
| new id | `RETURNING id` | `cur.lastrowid` | `RETURNING id INTO :out` | `OUTPUT INSERTED.id` |
| unique violation | `UniqueViolation`, sqlstate `23505` | `IntegrityError`, 1062 | `IntegrityError`, ORA-00001 | `IntegrityError`, 2627 / 2601 |
| after an error | whole transaction aborted | only that statement undone | only that statement undone | depends on `XACT_ABORT` |
| pool used here | psycopg_pool | SQLAlchemy QueuePool | `oracledb.create_pool` | SQLAlchemy QueuePool |

## Run it

From `databases/` (the containers are started with `make up` or `docker compose up -d --wait postgresql`):

```bash
pip install -r requirements.txt
python connect/python/postgresql/postgresql.py
PG_HOST=db.internal PG_PASSWORD=secret python connect/python/postgresql/postgresql.py

make -C connect/python test DBS=postgresql       # unit, integration, golden output
make -C connect/python run DB=postgresql
```

## When to use it

- psycopg 3 directly when you want plain SQL and full control (COPY, LISTEN/NOTIFY, server-side cursors).
- psycopg_pool in any long-running program (a web app, a worker): opening a PostgreSQL
  connection forks a server process and costs milliseconds.
- SQLAlchemy Core when you want SQL built from Python objects, or one code base for several
  databases; it adds a layer and its own pool.
- An external pooler (PgBouncer) when many processes each keep their own pool and the server
  runs out of connections.

## Common mistakes

- Building SQL with f-strings or `%` formatting: SQL injection, and broken queries for titles with quotes.
- Catching an error and carrying on in the same transaction: every next statement fails with
  `InFailedSqlTransaction` until `rollback()`.
- Reading first and then trusting `with conn.transaction()` to commit: it was only a savepoint.
- Expecting `with psycopg.connect()` to keep the connection open afterwards: it closes it.
- A pool with `max_size` larger than the server's `max_connections` divided by the number of processes.
- Forgetting that the identity sequence is not transactional: gaps in ids are normal.
- Printing the connection string with the password in it.
