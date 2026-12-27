# Connecting to MySQL from Python (PyMySQL, SQLAlchemy QueuePool and Core)

Author: Animesh Kumar Dubey

PyMySQL is a pure Python driver for MySQL: no C library to install, and the same DB-API 2.0
interface as the other drivers in this folder. This lesson shows the full life cycle of an
application connection: settings from the environment, a connection that is closed for
sure, parameters instead of string formatting, rows into dataclasses, a transaction, the
duplicate-key error, and a pool. PyMySQL has no pool of its own, so the pool comes from
SQLAlchemy's `QueuePool`. Everything lives in the database `t_connect_python`.

| File | What it shows |
|---|---|
| [`mysql.py`](mysql.py) | `MYSQL_*` settings, `DictCursor`, `%s` parameters, `executemany`, `lastrowid`, an all-or-nothing batch, `IntegrityError` 1062 (`ER.DUP_ENTRY`), statement-level rollback, `QueuePool` sizing and `sqlalchemy.exc.TimeoutError`, SQLAlchemy Core |

## How it works

1. **Connect.** `settings()` reads `MYSQL_HOST`, `MYSQL_PORT`, `MYSQL_USER` and
   `MYSQL_PASSWORD` (the database is always `t_connect_python`); `charset="utf8mb4"` stores any
   Unicode character (MySQL's old `utf8` stops at three bytes).
2. **`with pymysql.connect(...) as conn`** only closes the connection. Unlike psycopg it does
   NOT commit, so the lesson calls `conn.commit()` itself. Autocommit is off by default.
3. **Parameters.** PyMySQL escapes values on the client and splices them into the text
   (MySQL's text protocol), which is safe because the driver does it; the problem is
   doing it yourself with an f-string, which the lesson shows leaking every row.
4. **Rows into objects.** `DictCursor` returns dicts keyed by column name; `Book(**row)`
   builds the dataclass. `DECIMAL` arrives as `Decimal`.
5. **Transactions.** A batch with a duplicate is rolled back as a whole; the
   `AUTO_INCREMENT` values it used are gone, so ids have a gap.
6. **Errors.** `pymysql.err.IntegrityError` with `e.args[0] == 1062`
   (`pymysql.constants.ER.DUP_ENTRY`). MySQL undoes only the failed statement: inside the
   transaction the earlier insert is still there until you roll back. A deadlock (error 1213)
   is the exception: it rolls back the whole transaction.
7. **Pool.** `create_engine(..., pool_size=2, max_overflow=0, pool_timeout=...,
   pool_pre_ping=True, pool_recycle=...)`. Two borrowed connections and a third request
   waits `pool_timeout` seconds, then raises `sqlalchemy.exc.TimeoutError`.
   `pool_recycle` replaces connections before MySQL's `wait_timeout` closes them.
8. **SQLAlchemy Core** compiles a `select()` with `%(year_1)s` placeholders and hands
   the values to PyMySQL separately, which escapes them as in step 3.

## Comparison with the other databases

See the table in [`../postgresql/README.md`](../postgresql/README.md#comparison-with-the-other-databases).
The point specific to MySQL: an error inside a transaction undoes only that statement, so
your code must decide whether to roll back the rest.

## Run it

```bash
pip install -r requirements.txt                 # from databases/
python connect/python/mysql/mysql.py
make -C connect/python test DBS=mysql
```

## When to use it

- PyMySQL when you want no compiled dependency; `mysqlclient` (C) is faster for heavy loads,
  with the same interface.
- A pool in any long-running program; SQLAlchemy's `QueuePool` works even if you never use the ORM.

## Common mistakes

- Expecting `with conn:` to commit: it closes, and uncommitted work is rolled back by the server.
- Assuming a failed statement aborted the whole transaction (that is PostgreSQL); in MySQL
  the earlier statements stay until you roll back.
- Carrying on after a deadlock (1213) as if only one statement had failed: the earlier rows are
  gone too, so run the whole transaction again.
- `charset="utf8"` instead of `utf8mb4`: emoji and some CJK characters fail.
- No `pool_recycle` or pre-ping: the first query after a quiet night fails with "MySQL server has gone away".
- String formatting of SQL.
