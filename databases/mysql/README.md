# MySQL: extra lessons

Author: Animesh Kumar Dubey

The shared SQL lessons in [`../sql`](../sql) run the same queries on PostgreSQL, MySQL,
Oracle and SQL Server. The lessons in this folder cover what only MySQL has, or what MySQL
does very differently. They run on MySQL 8.4 LTS (the `mysql:8.4` container in
[`../docker-compose.yml`](../docker-compose.yml)), and like the core lessons every one is
checked against its own `expected.json`.

## What makes MySQL different

- **Pluggable storage engines, InnoDB by default.** Every InnoDB table is a B-tree clustered on
  its primary key, and every secondary index stores that key: the choice of primary key shapes
  performance more than in any other database here.
- **MVCC with undo logs.** Updates change rows in place and keep the old image in the undo log;
  purge threads clean up, so there is no `VACUUM`.
- **Replication is built around the binary log.** Row-based logical replication with GTIDs is the
  standard way to run replicas, and the same log drives change data capture tools.
- **A database is a schema.** `CREATE DATABASE` and `CREATE SCHEMA` are synonyms; the lesson runner
  gives every lesson its own database.
- **Optimizer hints and invisible indexes** are first-class: `/*+ INDEX(...) */`, `JOIN_ORDER`,
  `SET_VAR`, and indexes that can be hidden from the optimizer without dropping them.
- **JSON without a jsonb-style index.** A binary `JSON` type, `JSON_TABLE`, and multi-valued
  indexes on JSON arrays instead of GIN.
- **Partitioning with HASH, KEY and LINEAR variants**, but every unique key must contain the
  partitioning columns and partitioned tables cannot have foreign keys.
- **Lenient by tradition.** `ONLY_FULL_GROUP_BY` and strict mode are on by default since 5.7, but
  older code may rely on silent truncation and loose `GROUP BY`.

## Extra lessons

| Lesson | What it teaches |
|---|---|
| [`innodb`](innodb) | the clustered primary key, hidden `DB_TRX_ID` / `DB_ROLL_PTR` columns, secondary indexes that carry the PK (`INNODB_INDEXES.N_FIELDS`), `GEN_CLUST_INDEX`, why random UUID keys hurt, `UUID_TO_BIN(u, 1)`, row formats, `AUTO_INCREMENT` gaps and lock mode |
| [`explainanalyze`](explainanalyze) | `EXPLAIN` in traditional, `TREE` and `JSON` formats, `EXPLAIN ... INTO`, `EXPLAIN ANALYZE` before and after indexing (hash join versus nested loop), hints `INDEX`, `NO_INDEX`, `JOIN_ORDER`, `SET_VAR`, invisible indexes, histograms |
| [`jsontable`](jsontable) | `JSON_TABLE` with `NESTED PATH`, `FOR ORDINALITY`, `EXISTS PATH`, `DEFAULT ... ON EMPTY` / `ON ERROR`, sibling nested paths, JSON parameters as rows, `MEMBER OF`, `JSON_CONTAINS`, `JSON_OVERLAPS`, multi-valued indexes |
| [`keypartitioning`](keypartitioning) | `PARTITION BY HASH`, `KEY` and `LINEAR KEY`, rows per partition with `PARTITION (p0)`, `COALESCE PARTITION`, the unique key rule, no foreign keys, RANGE with HASH subpartitions, pruning in `EXPLAIN`, `TABLE_ROWS` estimates |
| [`replication`](replication) | the binary log (`SHOW BINARY LOG STATUS`, `SHOW BINLOG EVENTS`), binlog formats and unsafe statements, GTIDs, replica status views, and a tested two-container source/replica setup with `CHANGE REPLICATION SOURCE TO` and `START REPLICA` |

## Shared core lessons

These run on all four databases, MySQL included, with the differences explained in each README:
[`datatypes`](../sql/datatypes), [`querying`](../sql/querying), [`joins`](../sql/joins),
[`aggregates`](../sql/aggregates), [`subqueries`](../sql/subqueries), [`ctes`](../sql/ctes),
[`partitionby`](../sql/partitionby), [`ranking`](../sql/ranking),
[`valuefunctions`](../sql/valuefunctions), [`windowpatterns`](../sql/windowpatterns),
[`setoperations`](../sql/setoperations), [`pivot`](../sql/pivot), [`indexes`](../sql/indexes),
[`transactions`](../sql/transactions), [`schemadesign`](../sql/schemadesign),
[`views`](../sql/views), [`procedures`](../sql/procedures), [`partitioning`](../sql/partitioning),
[`json`](../sql/json), [`security`](../sql/security), [`operations`](../sql/operations).

## Run them

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=mysql/innodb DB=mysql     # print what one lesson's queries return
make check LESSON=mysql/innodb            # compare with expected.json
python3 tools/sqlrun.py check mysql/innodb mysql/explainanalyze mysql/jsontable \
    mysql/keypartitioning mysql/replication
```

Each lesson runs in a fresh database (`t_mysql_<lesson>`) with the shared sample data loaded
first. By hand: `mysql -h 127.0.0.1 -u root -ptutorial`, then `CREATE DATABASE demo; USE demo;`,
`SOURCE ../sql/seed/mysql.sql;` and the lesson's `mysql.sql`.
