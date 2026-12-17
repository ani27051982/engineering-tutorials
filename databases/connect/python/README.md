# Connecting to databases from Python

Author: Animesh Kumar Dubey

Six lessons, one per database, each a single runnable file. They all do the same job on a
small `books` table (or collection, or set of hashes) so the drivers can be compared line by
line: read connection settings from environment variables, open and close a connection
safely, pass user input as parameters (and show what string formatting does instead), turn
rows into dataclasses, run a transaction, recognise a unique violation by its driver
exception and error code, and use a connection pool. The SQL lessons end with a short
SQLAlchemy Core section.

| Database | Driver | Pool | File |
|---|---|---|---|
| [PostgreSQL](postgresql) | psycopg 3 | psycopg_pool | [`postgresql.py`](postgresql/postgresql.py) |
| [MySQL](mysql) | PyMySQL | SQLAlchemy QueuePool | [`mysql.py`](mysql/mysql.py) |
| [Oracle](oracle) | python-oracledb (thin) | `oracledb.create_pool` | [`oracle.py`](oracle/oracle.py) |
| [SQL Server](sqlserver) | pymssql | SQLAlchemy QueuePool | [`sqlserver.py`](sqlserver/sqlserver.py) |
| [MongoDB](mongodb) | pymongo | built into `MongoClient` | [`mongodb.py`](mongodb/mongodb.py) |
| [Redis](redis) | redis-py | `ConnectionPool`, `BlockingConnectionPool` | [`redis.py`](redis/redis.py) |

Each file has a docstring with the gotchas, small functions the tests call, `demo(out)` (a
deterministic walkthrough compared with
`../../tests/regression/golden/connect-python-<db>.txt`) and `main()`.

## Namespaces

Every lesson works only in its own namespace and recreates it on each run, so it is safe on
the shared containers: schema `t_connect_python` (PostgreSQL), database `t_connect_python`
(MySQL, SQL Server, MongoDB), table `T_CONNECT_PYTHON_BOOKS` (Oracle), key prefix
`t_connect_python:` (Redis).

## Environment variables

| Database | Variables (defaults match `databases/docker-compose.yml`) |
|---|---|
| PostgreSQL | `PG_HOST`, `PG_PORT`, `PG_USER`, `PG_PASSWORD`, `PG_DATABASE` |
| MySQL | `MYSQL_HOST`, `MYSQL_PORT`, `MYSQL_USER`, `MYSQL_PASSWORD` |
| Oracle | `ORACLE_HOST`, `ORACLE_PORT`, `ORACLE_SERVICE`, `ORACLE_USER`, `ORACLE_PASSWORD` |
| SQL Server | `MSSQL_HOST`, `MSSQL_PORT`, `MSSQL_USER`, `MSSQL_PASSWORD` |
| MongoDB | `MONGODB_URL` |
| Redis | `REDIS_URL` |

## Run it

From `databases/`, with the containers up (`make up`):

```bash
pip install -r requirements.txt                 # drivers, psycopg_pool, SQLAlchemy, pytest
python connect/python/postgresql/postgresql.py  # any lesson
make -C connect/python run DB=redis
make -C connect/python run-all DBS=postgresql,redis
make -C connect/python test DBS=postgresql      # unit, integration and golden tests
make -C connect/python golden DBS=mysql         # rewrite golden files after an intended change
```

The tests live with the other database tests: `../../tests/unit/test_connect_python.py`,
`../../tests/integration/test_connect_python_integration.py` and
`../../tests/regression/test_connect_python_golden.py`. A test for a database not in `DBS`
is skipped.
