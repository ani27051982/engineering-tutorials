# Connecting an application to a database

Author: Animesh Kumar Dubey

The other folders in `databases/` teach each database through SQL or its own commands. This
folder is about the other side: the application. How a program in Python, Node.js or Java
reads its connection settings, opens and closes a connection, sends user input safely,
turns rows into objects, controls a transaction, recognises a unique violation and reuses
connections through a pool. Every lesson does the same job on the same small `books` data,
so you can compare one database across languages, or one language across databases.

## The matrix

| Database | Python | Node.js | Java |
|---|---|---|---|
| PostgreSQL | [`postgresql.py`](python/postgresql/postgresql.py) ([README](python/postgresql/README.md)) | [`postgresql.js`](nodejs/postgresql.js) | JDBC and HikariCP: [`java/jdbc`](../../java/jdbc), JPA: [`java/hibernate`](../../java/hibernate) |
| MySQL | [`mysql.py`](python/mysql/mysql.py) ([README](python/mysql/README.md)) | [`mysql.js`](nodejs/mysql.js) | [`java/jdbc`](../../java/jdbc), [`java/hibernate`](../../java/hibernate) |
| Oracle | [`oracle.py`](python/oracle/oracle.py) ([README](python/oracle/README.md)) | [`oracle.js`](nodejs/oracle.js) | [`java/jdbc`](../../java/jdbc), [`java/hibernate`](../../java/hibernate) |
| SQL Server | [`sqlserver.py`](python/sqlserver/sqlserver.py) ([README](python/sqlserver/README.md)) | [`sqlserver.js`](nodejs/sqlserver.js) | [`java/jdbc`](../../java/jdbc), [`java/hibernate`](../../java/hibernate) |
| MongoDB | [`mongodb.py`](python/mongodb/mongodb.py) ([README](python/mongodb/README.md)) | [`mongodb.js`](nodejs/mongodb.js) | [`MongoDbExample.java`](java/src/main/java/com/tutorials/connect/mongodb/MongoDbExample.java) |
| Redis | [`redis.py`](python/redis/redis.py) ([README](python/redis/README.md)) | [`redis.js`](nodejs/redis.js) | [`RedisExample.java`](java/src/main/java/com/tutorials/connect/redis/RedisExample.java) |

Language overviews: [`python/README.md`](python/README.md), [`nodejs/README.md`](nodejs/README.md),
[`java/README.md`](java/README.md). Spring examples: [`spring/spring-mvc`](../../spring/spring-mvc)
and [`spring/spring-boot`](../../spring/spring-boot).

## Drivers

| Database | Python | Node.js (npm) | Java (Maven) |
|---|---|---|---|
| PostgreSQL | psycopg 3, psycopg_pool, SQLAlchemy | `pg` | `postgresql` JDBC driver (in `java/jdbc`) |
| MySQL | PyMySQL, SQLAlchemy | `mysql2` | MySQL Connector/J `mysql-connector-j` (in `java/jdbc`) |
| Oracle | python-oracledb | `oracledb` | Oracle JDBC `ojdbc11` (in `java/jdbc`) |
| SQL Server | pymssql, SQLAlchemy | `mssql` (tedious) | Microsoft JDBC Driver `mssql-jdbc` (in `java/jdbc`) |
| MongoDB | pymongo | `mongodb` | `mongodb-driver-sync` |
| Redis | redis-py | `redis` (node-redis) | Jedis (Lettuce compared in the README) |

The exact versions are pinned in [`../requirements.txt`](../requirements.txt),
[`nodejs/package-lock.json`](nodejs/package-lock.json) and [`java/pom.xml`](java/pom.xml).

## How it works

Every lesson follows the same seven steps:

1. **Settings from the environment** (`PG_*`, `MYSQL_*`, `ORACLE_*`, `MSSQL_*`, `MONGODB_URL`,
   `REDIS_URL`), with the values of [`../docker-compose.yml`](../docker-compose.yml) as
   defaults, and the password masked in anything printed.
2. **Open and always close**: `with` (Python), `try`/`finally` (Node.js), try-with-resources (Java).
3. **Parameters, not string building**: each lesson builds the unsafe version too and shows
   that `x' OR '1'='1` (or a MongoDB `$ne` operator) returns every row.
4. **Rows into objects**: dataclasses, a `Book` class, a POJO or a record, keeping money exact.
5. **One transaction**: a batch with a duplicate in it changes nothing; a clean batch commits.
6. **The unique violation** recognised by the driver's exception class and the error code,
   not by the message text.
7. **A pool** of two connections: many borrows reuse them, and the third concurrent borrow
   waits and then fails with the driver's own error.

Each lesson works only inside its own namespace (`t_connect_python`, `t_connect_nodejs`,
`t_connect_java`) and recreates it on each run, so the lessons can run against shared
servers and run again and again.

## Comparison

| Behaviour | PostgreSQL | MySQL | Oracle | SQL Server | MongoDB | Redis |
|---|---|---|---|---|---|---|
| error inside a transaction | whole transaction aborted until rollback | that statement undone | that statement undone | depends on `XACT_ABORT` | transaction aborted | no rollback in `MULTI`/`EXEC` |
| unique violation code | SQLSTATE 23505 | 1062 | ORA-00001 | 2627 / 2601 | 11000 | none (the script reports it) |
| injection risk | SQL text | SQL text | SQL text | SQL text | operators in a filter | Lua or key names built from text |
| pool | library (psycopg_pool, `pg.Pool`, HikariCP) | library | driver pool | library | inside the client | inside the client |

## Run it

From `databases/`, with the containers up (`make up`):

```bash
pip install -r requirements.txt                  # Python drivers
(cd connect/nodejs && npm ci)                    # Node.js drivers
make test-connect                                # all three languages, all six databases
make test-connect DBS=postgresql                 # only what PostgreSQL needs (other tests skip)
make -C connect/python run DB=oracle
make -C connect/nodejs run DB=oracle
make -C connect/java run DEMO=com.tutorials.connect.redis.RedisExample
```

## When to use what

- A plain driver when you write SQL yourself and want to see every round trip.
- A pool in every long-running process; one connection only in short scripts.
- A query builder (SQLAlchemy Core) or an ORM (Hibernate, JPA) when the mapping code grows,
  but learn the driver first: they all end up doing the steps above.

## Common mistakes

- Building queries or filters from strings with user input in them.
- Opening a connection (or a client) per request instead of using a pool.
- Not returning connections to the pool, so it runs dry under load.
- Catching an error and continuing in a transaction that the database already aborted.
- Floating point for money.
- Matching errors on message text, which changes between versions and languages.
