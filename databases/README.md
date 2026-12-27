# Databases: SQL and NoSQL, side by side

Author: Animesh Kumar Dubey

[![PostgreSQL](https://github.com/ani27051982/engineering-tutorials/actions/workflows/postgresql.yml/badge.svg?branch=main)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/postgresql.yml)
[![MySQL](https://github.com/ani27051982/engineering-tutorials/actions/workflows/mysql.yml/badge.svg?branch=main)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/mysql.yml)
[![Oracle](https://github.com/ani27051982/engineering-tutorials/actions/workflows/oracle.yml/badge.svg?branch=main)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/oracle.yml)
[![SQL Server](https://github.com/ani27051982/engineering-tutorials/actions/workflows/sqlserver.yml/badge.svg?branch=main)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/sqlserver.yml)
[![MongoDB](https://github.com/ani27051982/engineering-tutorials/actions/workflows/mongodb.yml/badge.svg?branch=main)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/mongodb.yml)
[![Redis](https://github.com/ani27051982/engineering-tutorials/actions/workflows/redis.yml/badge.svg?branch=main)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/redis.yml)
[![coverage (postgresql)](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/postgresql--databases.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/postgresql.yml)
[![coverage (mysql)](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/mysql--databases.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/mysql.yml)
[![coverage (oracle)](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/oracle--databases.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/oracle.yml)
[![coverage (sqlserver)](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/sqlserver--databases.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/sqlserver.yml)
[![coverage (mongodb)](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/mongodb--databases.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/mongodb.yml)
[![coverage (redis)](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/redis--databases.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/redis.yml)

Six databases, taught the way the language tutorials are: small lessons, every one runnable
and tested against the real server in CI.

| Database | Version | Lessons |
|---|---|---|
| PostgreSQL | 17 (with pgvector) | the 21 shared SQL lessons plus [9 extras](postgresql/README.md) |
| MySQL | 8.4 LTS | the 21 shared SQL lessons plus [5 extras](mysql/README.md) |
| Oracle | 23ai Free (the container reports the newer name, 26ai, version 23.26) | the 21 shared SQL lessons plus [7 extras](oracle/README.md) |
| SQL Server | 2022 Developer | the 21 shared SQL lessons plus [9 extras](sqlserver/README.md) |
| MongoDB | 8.0 (replica set) | [7 lessons](mongodb/README.md) in Python |
| Redis | 7.4 (Redis Stack) | [8 lessons](redis/README.md) in Python |

Every SQL lesson folder holds one script per database (`postgresql.sql`, `mysql.sql`,
`oracle.sql`, `sqlserver.sql`), so you can read the same idea in four dialects side by side.
All of them run on one shared sample data set (departments, employees, customers, products,
orders, order items, daily sales): see [sql/README.md](sql/README.md).

## Shared SQL lessons (all four SQL databases)

| # | Lesson | What it covers |
|---|---|---|
| 1 | [`datatypes`](sql/datatypes) | Setup and data types: connecting, CREATE TABLE, choosing types |
| 2 | [`querying`](sql/querying) | Querying: SELECT, WHERE, ORDER BY, DISTINCT, LIMIT, CASE, COALESCE |
| 3 | [`joins`](sql/joins) | Joins: inner, outer, cross, self, semi and anti joins |
| 4 | [`aggregates`](sql/aggregates) | Aggregates: COUNT, SUM, AVG, GROUP BY, HAVING, ROLLUP, string aggregation |
| 5 | [`subqueries`](sql/subqueries) | Subqueries: scalar, correlated, IN, EXISTS, ANY/ALL, derived tables |
| 6 | [`ctes`](sql/ctes) | Common table expressions: WITH, several CTEs, recursive CTEs |
| 7 | [`partitionby`](sql/partitionby) | PARTITION BY and window frames: running totals, moving averages, share of total |
| 8 | [`ranking`](sql/ranking) | Ranking functions: ROW_NUMBER, RANK, DENSE_RANK, NTILE, PERCENT_RANK, CUME_DIST |
| 9 | [`valuefunctions`](sql/valuefunctions) | Value functions: LAG, LEAD, FIRST_VALUE, LAST_VALUE, NTH_VALUE |
| 10 | [`windowpatterns`](sql/windowpatterns) | Window function patterns: top N per group, latest row, percent of total, duplicates, gaps and islands, medians |
| 11 | [`setoperations`](sql/setoperations) | Set operations: UNION, UNION ALL, INTERSECT, EXCEPT / MINUS |
| 12 | [`pivot`](sql/pivot) | Pivot and unpivot: rows to columns and back |
| 13 | [`indexes`](sql/indexes) | Indexes: B-trees, composite and covering indexes, partial and expression indexes, plans |
| 14 | [`transactions`](sql/transactions) | Transactions: COMMIT, ROLLBACK, savepoints, isolation levels and locks |
| 15 | [`schemadesign`](sql/schemadesign) | Schema design: keys, constraints and normalization |
| 16 | [`views`](sql/views) | Views, updatable views and materialized views |
| 17 | [`procedures`](sql/procedures) | Stored procedures, functions, error handling and triggers |
| 18 | [`partitioning`](sql/partitioning) | Partitioning: range, list and hash |
| 19 | [`json`](sql/json) | JSON in SQL databases |
| 20 | [`security`](sql/security) | Security: users, roles, GRANT/REVOKE and row-level security |
| 21 | [`operations`](sql/operations) | Operations: backup and restore, replication, statistics and performance tuning |

## PostgreSQL extras

| Lesson | What it covers |
|---|---|
| [`arrays`](postgresql/arrays) | Arrays: array columns, ANY/ALL, unnest, array_agg and GIN indexes |
| [`distincton`](postgresql/distincton) | DISTINCT ON: the first row of each group |
| [`extensions`](postgresql/extensions) | Extensions: CREATE EXTENSION, pg_trgm fuzzy search and pgcrypto |
| [`filter`](postgresql/filter) | Aggregate FILTER (WHERE ...) versus CASE |
| [`generateseries`](postgresql/generateseries) | generate_series: numbers, dates, calendars and filling gaps |
| [`jsonb`](postgresql/jsonb) | jsonb: operators, updates, SQL/JSON path and GIN indexes |
| [`lateral`](postgresql/lateral) | LATERAL joins: a subquery that runs once per row |
| [`mvcc`](postgresql/mvcc) | MVCC and VACUUM: row versions, dead tuples, HOT updates and wraparound |
| [`pgvector`](postgresql/pgvector) | pgvector: similarity search inside PostgreSQL |

## MySQL extras

| Lesson | What it covers |
|---|---|
| [`explainanalyze`](mysql/explainanalyze) | Reading MySQL plans: EXPLAIN, EXPLAIN ANALYZE, optimizer hints and invisible indexes |
| [`innodb`](mysql/innodb) | InnoDB: the clustered primary key, secondary indexes, UUID keys and AUTO_INCREMENT |
| [`jsontable`](mysql/jsontable) | JSON_TABLE and multi-valued indexes |
| [`keypartitioning`](mysql/keypartitioning) | HASH, KEY and LINEAR KEY partitioning, subpartitions and pruning |
| [`replication`](mysql/replication) | Replication: the binary log, binlog formats, GTIDs, source and replica |

## Oracle extras

| Lesson | What it covers |
|---|---|
| [`bulkcollect`](oracle/bulkcollect) | Bulk processing: BULK COLLECT, LIMIT, FORALL, SAVE EXCEPTIONS |
| [`connectby`](oracle/connectby) | Hierarchical queries: CONNECT BY and recursive WITH |
| [`hints`](oracle/hints) | Execution plans, optimizer statistics and hints |
| [`merge`](oracle/merge) | MERGE: upserts, conditional updates, DELETE WHERE, DML error logging |
| [`partitioning`](oracle/partitioning) | Partitioning: interval, reference, automatic list, exchange |
| [`plsql`](oracle/plsql) | PL/SQL: blocks, variables, control flow, cursors, exceptions, packages |
| [`sequences`](oracle/sequences) | Sequences and identity columns |

## SQL Server extras

| Lesson | What it covers |
|---|---|
| [`apply`](sqlserver/apply) | CROSS APPLY and OUTER APPLY |
| [`indexes`](sqlserver/indexes) | Indexes: heaps, clustered, nonclustered, INCLUDE, filtered, columnstore |
| [`merge`](sqlserver/merge) | MERGE: OUTPUT $action, the known pitfalls, and UPDATE + INSERT |
| [`offsetfetch`](sqlserver/offsetfetch) | TOP, OFFSET ... FETCH and keyset paging |
| [`partitionschemes`](sqlserver/partitionschemes) | Partition functions, partition schemes, SPLIT / MERGE RANGE and SWITCH |
| [`pivot`](sqlserver/pivot) | PIVOT, UNPIVOT and dynamic PIVOT |
| [`querystore`](sqlserver/querystore) | Query Store: queries, plans, run-time statistics, plan forcing |
| [`temptables`](sqlserver/temptables) | temp tables, ##global temp tables, table variables and CTEs |
| [`tsql`](sqlserver/tsql) | T-SQL: variables, control flow, TRY...CATCH, table types, dynamic SQL |

## MongoDB

| Lesson | What it covers |
|---|---|
| [`aggregation`](mongodb/aggregation) | The aggregation pipeline |
| [`changestreams`](mongodb/changestreams) | Change streams and vector similarity |
| [`crud`](mongodb/crud) | CRUD: insert, find, update, delete, bulk writes and write concern |
| [`indexes`](mongodb/indexes) | Indexes: single field, compound (ESR), multikey, text, TTL, unique, partial, hidden |
| [`schemadesign`](mongodb/schemadesign) | Schema design: embedding, referencing, patterns, size limit and validation |
| [`transactions`](mongodb/transactions) | Transactions, read/write concerns, replica sets and sharding |
| [`windowfunctions`](mongodb/windowfunctions) | Window functions: $setWindowFields |

## Redis

| Lesson | What it covers |
|---|---|
| [`caching`](redis/caching) | Caching with Redis: TTLs, cache-aside, write-through, write-behind, stampedes, eviction |
| [`datatypes`](redis/datatypes) | Redis data types: strings, hashes, lists, sets, sorted sets, streams, bitmaps, HyperLogLog |
| [`leaderboards`](redis/leaderboards) | Leaderboards with sorted sets: top N, ranks, neighbours, ties, time windows |
| [`messaging`](redis/messaging) | Messaging with Redis: pub/sub and streams with consumer groups |
| [`persistence`](redis/persistence) | Persistence and scaling: RDB, AOF, replication, Sentinel, Redis Cluster |
| [`ratelimiting`](redis/ratelimiting) | Rate limiting and distributed locks with Redis |
| [`transactions`](redis/transactions) | Transactions in Redis: MULTI/EXEC, WATCH, Lua scripts and Functions |
| [`vectorsearch`](redis/vectorsearch) | Vector search with Redis Search: HNSW and FLAT indexes, KNN, hybrid filters, range queries |

## Connecting from an application

| Where | What |
|---|---|
| [`connect`](connect) | Python, Node.js and Java drivers for all six databases: settings, parameters, transactions, error codes and connection pools ([connect/README.md](connect/README.md)) |
| [`../java/jdbc`](../java/jdbc/README.md) | plain JDBC in ten lessons, DriverManager to HikariCP |
| [`../java/hibernate`](../java/hibernate/README.md) | plain Hibernate ORM 5, 6 and 7 with its own SessionFactory |
| [`../spring/spring-mvc`](../spring/spring-mvc/README.md) | Spring MVC 5, 6, 7: JdbcTemplate and JPA/Hibernate wired by hand |
| [`../spring/spring-boot`](../spring/spring-boot/README.md) | Spring Boot 2, 3, 4: JdbcTemplate/JdbcClient and Spring Data JPA by profile |
| [`../frontend/nestjs`](../frontend/nestjs) | NestJS 10 and 11: TypeORM on PostgreSQL, MySQL, Oracle and SQL Server |

All of those keep an in-memory database as the default and switch to a real one with
`DB=postgresql|mysql|oracle|sqlserver`.

## Run it

```bash
make up                                   # start all six databases (docker compose, with healthchecks)
pip install -r requirements.txt
make run LESSON=sql/ranking DB=oracle     # run one lesson and print its results
make check LESSON=sql/ranking             # compare it with expected.json on every database
make test                                 # unit, integration and regression tests (DBS=postgresql,mysql to narrow)
make test-connect DBS=redis               # the Python, Node.js and Java connect lessons
make down
```

You can also run any script in the database's own client (psql, mysql --force, SQL*Plus or
SQLcl, `sqlcmd -I`) after loading `sql/seed/<database>.sql`.

## Tests

| Kind | What it checks |
|---|---|
| unit | the script splitter, the layout rules and the pure functions, with no database |
| integration | every lesson runs end to end on each database named in `DBS` |
| regression | every checked query matches `expected.json` (or `expected.<db>.json` where a database really differs), and every Python demo matches its golden file |

CI runs one workflow per database, each against that database's container from
`docker-compose.yml`.

## Licences

Oracle Database Free and SQL Server Developer edition are free for development and learning.
Starting their containers accepts their licence terms.
