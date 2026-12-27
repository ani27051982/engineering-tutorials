# Connecting to SQL Server from Python (pymssql, SQLAlchemy QueuePool and Core)

Author: Animesh Kumar Dubey

pymssql talks to SQL Server through FreeTDS, which ships inside its wheels, so it needs no
ODBC driver. (`pyodbc` with Microsoft's ODBC driver is the other common choice; the code
would look the same apart from `?` placeholders.) This lesson connects, creates its own
database `t_connect_python`, uses parameters, reads rows as dicts into dataclasses, runs a
transaction, handles error 2627 and shows how `SET XACT_ABORT ON` changes what an error
does to a transaction. The pool comes from SQLAlchemy.

| File | What it shows |
|---|---|
| [`sqlserver.py`](sqlserver.py) | `MSSQL_*` settings, `tds_version="7.4"`, `%s` parameters, `OUTPUT INSERTED.id`, `as_dict=True`, an all-or-nothing batch, `IntegrityError` 2627 / 2601, `XACT_ABORT` off versus on, `QueuePool` sizing, SQLAlchemy Core |

## How it works

1. **Connect.** `MSSQL_HOST`, `MSSQL_PORT`, `MSSQL_USER`, `MSSQL_PASSWORD`. The lesson first
   connects to `master` with autocommit to create its database (`CREATE DATABASE` cannot run
   inside a transaction), then connects to `t_connect_python`.
2. **Parameters** use `%s`. pymssql quotes each value on the client and splices it into the
   text, as PyMySQL does; that is safe because the driver does the quoting correctly. Doing
   the same with an f-string is not, as the lesson's injection example shows.
3. **New ids** with `OUTPUT INSERTED.id` in the `INSERT` itself, which also works for many rows.
4. **Rows** as dicts with `cursor(as_dict=True)`; `DECIMAL` arrives as `Decimal`.
5. **Transactions.** Autocommit is off; the batch with a duplicate is rolled back.
6. **Errors.** `pymssql.IntegrityError`; `e.args[0]` is 2627 for a UNIQUE or PRIMARY KEY
   constraint and 2601 for a unique index. With `XACT_ABORT OFF` (the default) the failed
   statement is undone and the transaction stays open; with `XACT_ABORT ON` the whole
   transaction is rolled back at once.
7. **Pool.** `create_engine("mssql+pymssql://...", pool_size=2, max_overflow=0,
   pool_timeout=...)`; `@@SPID` identifies the server session; a third borrow raises
   `sqlalchemy.exc.TimeoutError`.

## Comparison with the other databases

See the table in [`../postgresql/README.md`](../postgresql/README.md#comparison-with-the-other-databases).
Specific to SQL Server: the effect of an error on the transaction is a session setting
(`XACT_ABORT`), so set it explicitly in code that relies on it.

## Run it

```bash
pip install -r requirements.txt                 # from databases/
python connect/python/sqlserver/sqlserver.py
make -C connect/python test DBS=sqlserver
```

## When to use it

- pymssql when you cannot install an ODBC driver; pyodbc plus "ODBC Driver 18 for SQL
  Server" when you need Azure AD authentication or the newest TDS features.
- `XACT_ABORT ON` in code that runs multi-statement transactions, so an error never leaves
  half of the work open.

## Common mistakes

- Not setting `tds_version`: some FreeTDS defaults negotiate an old protocol and lose types.
- Leaving `encryption` out for a server on another computer: pymssql then sends rows as plain
  text. Pass `encryption="require"` (FreeTDS does not check the certificate by default, so this
  stops an eavesdropper, not an impostor).
- Expecting `IDENTITY` values back after a rollback (they are not reused).
- Assuming an error rolled the transaction back when `XACT_ABORT` is off.
- `CREATE DATABASE` inside a transaction (it fails; use autocommit).
