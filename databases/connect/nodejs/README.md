# Connecting to databases from Node.js

Author: Animesh Kumar Dubey

[![coverage (postgresql)](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/postgresql--databases-connect-nodejs.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/postgresql.yml)
[![coverage (mysql)](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/mysql--databases-connect-nodejs.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/mysql.yml)
[![coverage (oracle)](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/oracle--databases-connect-nodejs.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/oracle.yml)
[![coverage (sqlserver)](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/sqlserver--databases-connect-nodejs.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/sqlserver.yml)
[![coverage (mongodb)](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/mongodb--databases-connect-nodejs.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/mongodb.yml)
[![coverage (redis)](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/redis--databases-connect-nodejs.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/redis.yml)

Six lessons, one per database, each a single ES module you can run with `node <db>.js`.
They do the same job as the Python lessons in [`../python`](../python) on the same small
`books` data, so the two languages can be read side by side: settings from environment
variables, a connection that is always closed (`finally`), parameters instead of template
strings, rows into a `Book` class, a transaction, a unique violation recognised by its
error class and code, and a pool. Every driver here is promise based; every lesson is
`async`.

| Database | Driver (npm) | Pool | File |
|---|---|---|---|
| PostgreSQL | `pg` (node-postgres) | `pg.Pool` | [`postgresql.js`](postgresql.js) |
| MySQL | `mysql2` (promise API) | `mysql.createPool` | [`mysql.js`](mysql.js) |
| Oracle | `oracledb` (thin mode) | `oracledb.createPool` | [`oracle.js`](oracle.js) |
| SQL Server | `mssql` (on tedious) | `new sql.ConnectionPool` | [`sqlserver.js`](sqlserver.js) |
| MongoDB | `mongodb` | built into `MongoClient` | [`mongodb.js`](mongodb.js) |
| Redis | `redis` (node-redis) | one client, or `createClientPool` | [`redis.js`](redis.js) |
| (shared) | | | [`books.js`](books.js): the `Book` class, the sample books, the injection string, output helpers |

Each lesson exports small functions (the tests call them), `demo(out)` (a deterministic
walkthrough compared with `../../tests/regression/golden/connect-nodejs-<db>.txt`) and
`main()`, guarded by `if (process.argv[1] === fileURLToPath(import.meta.url))` so that
importing the module runs nothing.

## How it works

1. **Settings.** The same environment variables as the Python lessons (`PG_*`, `MYSQL_*`,
   `ORACLE_*`, `MSSQL_*`, `MONGODB_URL`, `REDIS_URL`); defaults match
   `databases/docker-compose.yml`. Each lesson works only in its own namespace,
   `t_connect_nodejs` (schema, database or key prefix; table `t_connect_nodejs_books` in Oracle).
2. **Connections.** `await client.connect()` / `await conn.close()` in `try`/`finally`: an
   unclosed connection keeps the event loop alive and the process never exits.
3. **Parameters.** `$1` (pg), `?` (mysql2 `execute`, a server-side prepared statement),
   `:name` (oracledb), `@name` with a type (mssql `request.input`), plain values in a
   filter object (MongoDB), arguments to `eval` (Redis). Each lesson also builds the query
   from a template string and shows it leaking every row.
4. **Rows.** `Book.fromRow` lower-cases column names (Oracle returns upper case). Several
   drivers return exact numbers as strings or floats on purpose: pg returns `NUMERIC` and
   `bigint` as strings, tedious returns `DECIMAL` as a JavaScript number (a float), so the
   SQL Server lesson converts the price to text in SQL; oracledb gets a `fetchTypeHandler`.
5. **Transactions.** One connection for the whole transaction: `pool.connect()` (pg),
   `pool.getConnection()` (mysql2), `new sql.Transaction(pool)` (mssql),
   `session.withTransaction` (MongoDB), `MULTI`/`EXEC` and `WATCH` (Redis).
6. **Errors.** pg `err.code === '23505'`; mysql2 `err.errno === 1062` (`ER_DUP_ENTRY`);
   oracledb `err.errorNum === 1` (ORA-00001); mssql `err.number` 2627 or 2601 (and the
   `XACT_ABORT` difference); MongoDB `MongoServerError` / `MongoBulkWriteError` code 11000;
   Redis has no constraints, so the Lua script reports a duplicate.
7. **Pools.** Each lesson sizes a pool to two connections, borrows both, and shows what the
   third request gets: pg `timeout exceeded when trying to connect`, mysql2
   `No connections available.`, oracledb `NJS-040`, mssql `TimeoutError` (Failed to acquire
   a connection from the pool), node-redis pool `TimeoutError`.

## Syntax side by side

| Step | pg | mysql2 | oracledb | mssql | mongodb | redis |
|---|---|---|---|---|---|---|
| parameter | `$1` | `?` | `:title` | `@title` | `{ title }` | `arguments: [..]` |
| new id | `RETURNING id` | `result.insertId` | `RETURNING id INTO :id` | `OUTPUT INSERTED.id` | `insertedId` | not applicable |
| many rows | `unnest($1::text[], ...)` | `query('VALUES ?', [rows])` | `executeMany` | prepared statement in a loop | `insertMany` | `multi()` |
| unique error | `code '23505'` | `errno 1062` | `errorNum 1` | `number 2627` | `code 11000` | script returns 0 |

## Run it

From `databases/connect/nodejs`, with the containers up (`make up` in `databases/`) and Node.js 20.19 or later:

```bash
npm ci                              # installs the exact versions in package-lock.json
node postgresql.js                  # any lesson
make run DB=redis
make run-all DBS=postgresql,mongodb
make test DBS=postgresql            # unit, integration and golden tests (node:test)
make golden DBS=mysql               # rewrite a golden file after an intended change
```

Tests live in [`tests/`](tests): `unit` (no database), `integration` and `regression`
(golden output and named bugs). A test for a database not in `DBS` is skipped. Integration
and regression run with `--test-concurrency=1` because files for the same database share
its namespace.

## When to use it

- A pool in every server process; a single client only for scripts.
- mysql2 `execute` (prepared) for repeated statements, `query` for one-offs and bulk `VALUES ?`.
- oracledb thin mode unless you need a thick-mode-only feature.
- node-redis: one shared client is usually enough (commands are pipelined on one
  connection); use a pool only for blocking commands or `WATCH`.

## Common mistakes

- `pool.query('BEGIN')` and then more `pool.query` calls: each may run on a different connection.
- Forgetting `client.release()` (pg) or `conn.release()` (mysql2) in `finally`: the pool runs dry.
- Template strings for SQL or for a MongoDB filter built from request JSON.
- `trustServerCertificate: true` (mssql) for a server that is not on your own computer: the
  connection is encrypted, but anyone in between can pose as the server.
- A `rollback()` in `catch` that fails itself and replaces the first error (mssql after `XACT_ABORT`
  or a deadlock, any driver after a lost connection): report the first one.
- An empty `client.on('error')` handler with node-redis: it retries for ever, so a wrong address
  looks like a program that hangs. Log the error.
- Treating pg's `NUMERIC` strings or tedious's `DECIMAL` floats as exact numbers.
- `allowPublicKeyRetrieval: true` in mysql2 for a server on another computer, to silence
  `PUBLIC_KEY_RETRIEVAL_NOT_ALLOWED`: set `ssl` instead, or anyone in between can learn the password.
- `multipleStatements: true` in mysql2: it makes stacked-query injection possible (the lesson leaves it off).
- No `pool.on('error')` handler with pg: an idle connection dropped by the server crashes the process.
