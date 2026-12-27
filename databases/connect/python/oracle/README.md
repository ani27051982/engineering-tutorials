# Connecting to Oracle from Python (python-oracledb, create_pool, SQLAlchemy Core)

Author: Animesh Kumar Dubey

python-oracledb is Oracle's own driver for Python (the successor of cx_Oracle). In its
default thin mode it speaks Oracle's network protocol itself, so no Oracle Client libraries
are needed. This lesson connects to the pluggable database `FREEPDB1`, uses bind variables,
turns rows into dataclasses, runs a transaction, handles ORA-00001 and uses the driver's
own session pool. Oracle has no separate database per lesson here, so the table name
carries the namespace: `T_CONNECT_PYTHON_BOOKS`.

| File | What it shows |
|---|---|
| [`oracle.py`](oracle.py) | `ORACLE_*` settings and the `host:port/service` DSN, `:name` bind variables, an output type handler for exact `NUMBER`s, `RETURNING ... INTO`, `rowfactory`, statement-level rollback, `IntegrityError` ORA-00001, `oracledb.create_pool` with `POOL_GETMODE_TIMEDWAIT`, SQLAlchemy Core |

## How it works

1. **Connect.** `ORACLE_HOST`, `ORACLE_PORT`, `ORACLE_SERVICE`, `ORACLE_USER` and
   `ORACLE_PASSWORD` build `localhost:1521/FREEPDB1` (Easy Connect). The service name picks
   the pluggable database; connecting to the container database `FREE` would put the
   table in the wrong place.
2. **Bind variables** (`:title`) are sent apart from the SQL text. Besides safety, Oracle
   caches the parsed statement per text, so the same text with different values is parsed
   once; literals pasted into the text fill the shared pool with one-off statements.
3. **Numbers.** Oracle `NUMBER` comes back as `float` unless you ask otherwise; the lesson's
   output type handler returns `Decimal`. `NUMBER` keeps no trailing zeros, so 45.00 comes
   back as `Decimal('45')`.
4. **New ids** with `INSERT ... RETURNING id INTO :out` and `cur.var(int)`.
5. **Transactions.** Oracle starts a transaction with the first DML and keeps it until
   `commit()` or `rollback()`; closing a connection with open work rolls it back. A failed
   statement is undone on its own; the rest of the transaction stays.
6. **Errors.** `oracledb.IntegrityError`; `e.args[0].code == 1` and `full_code == "ORA-00001"`.
7. **Pool.** `oracledb.create_pool(min=1, max=2, increment=1,
   getmode=oracledb.POOL_GETMODE_TIMEDWAIT, wait_timeout=...)`. A third `acquire()` waits,
   then fails with `DPY-4005`. The server session is identified by `SID` and `SERIAL#` from
   `v$session`.
8. **SQLAlchemy Core** with `oracle+oracledb` and `service_name` in the query string.

## Comparison with the other databases

See the table in [`../postgresql/README.md`](../postgresql/README.md#comparison-with-the-other-databases).
Specific to Oracle: no `BOOLEAN` before 23ai, `''` is `NULL`, identifiers are upper case
unless quoted, and DDL commits the open transaction.

## Run it

```bash
pip install -r requirements.txt                 # from databases/
python connect/python/oracle/oracle.py
make -C connect/python test DBS=oracle
```

## When to use it

- Thin mode for almost everything; thick mode (Instant Client) only for features that need
  it, such as some advanced queuing or older server versions.
- The driver's pool rather than SQLAlchemy's when you use Oracle features such as DRCP or
  session tagging.

## Common mistakes

- Comparing prices as floats because `NUMBER` arrived as `float`.
- Connecting to the container database instead of the pluggable one.
- Literals in SQL text: injection, and a hard parse for every distinct value.
- `VARCHAR2(200)` for text in any language: that is 200 bytes, and `é` takes two (`ORA-12899`).
  Write `VARCHAR2(200 CHAR)`.
- Running DDL in the middle of a transaction (it commits what came before).
- `getmode` left at the default wait-forever mode in a web app: a leak hangs requests instead of failing.
