# Hibernate tutorials: plain Hibernate ORM 5, 6 and 7

Author: Animesh Kumar Dubey

Hibernate ORM without Spring: Hibernate's own `SessionFactory` and `Session`, configured from
`hibernate.cfg.xml` or from code, talking to a database through JDBC (see [`../jdbc`](../jdbc/README.md)
for what lies underneath). One Maven module per major version, the same eleven lessons and the
same running example in each, so comparing two folders shows exactly what an upgrade changes.

| Folder | Hibernate ORM | Persistence API | Java | Maven group | Tests (unit / integration / regression) |
|---|---|---|---|---|---|
| [`hibernate-5`](hibernate-5/README.md) | 5.6.15.Final (end of life) | `javax.persistence` (JPA 2.2) | 11 | `org.hibernate` | 35 / 12 / 18 |
| [`hibernate-6`](hibernate-6/README.md) | 6.6.59.Final | `jakarta.persistence` 3.1 | 17 | `org.hibernate.orm` | 33 / 12 / 18 |
| [`hibernate-7`](hibernate-7/README.md) | 7.4.18.Final | `jakarta.persistence` 3.2 | 21 | `org.hibernate.orm` | 35 / 12 / 18 |

Counts are test methods. Nine integration tests per module run only against a real database
(`DB=postgresql|mysql|oracle|sqlserver`); everything else runs on H2 in memory with nothing
installed.

## The running example

A small library in every module: `Publisher` (with an embedded `Address`), `Author`, `Book`,
`BookDetail` (a one-to-one sharing the book's id) and `Tag` (many-to-many with books). Seven
authors, ten books, six tags, three publishers, seeded the same way everywhere. SEQUENCE ids for
everything except `Tag`, which uses IDENTITY on purpose, to show what IDENTITY costs.

## Lessons

Every lesson is one class with a `demo(PrintStream)` and a `main`, in the package named below
under `com.tutorials.hibernate5`, `...hibernate6` or `...hibernate7`.

| # | Lesson | Package / class | What it covers | What differs between versions |
|---|---|---|---|---|
| 1 | Bootstrapping | `bootstrapping.BootstrappingLesson` | `hibernate.cfg.xml` + `Configuration`, `StandardServiceRegistryBuilder` + `MetadataSources`, `SessionFactory` vs `Session`, `hbm2ddl.auto`, switching databases, `validate` | 5: versioned dialects set explicitly, `SchemaExport`. 6: dialect detected, `getSchemaManager()`. 7: also `HibernatePersistenceConfiguration` (JPA 3.2) and `SchemaManager.truncate()` |
| 2 | Entities and mapping | `mapping.MappingLesson` | ids (IDENTITY vs SEQUENCE and why IDENTITY disables batching), columns, enums, embeddables, `java.time`, an `AttributeConverter` | 6 and 7: JSON column with `@JdbcTypeCode(SqlTypes.JSON)`, `Instant` with time zone, enum check constraints |
| 3 | Relationships | `relationships.RelationshipsLesson` | one-to-one (`@MapsId`), one-to-many, many-to-many, owning side, cascades, `orphanRemoval` | none |
| 4 | Fetching | `fetching.FetchingLesson` | lazy vs eager, N+1 counted with `Statistics`, `join fetch`, entity graphs, batch fetching, `LazyInitializationException` | 5: `join fetch` duplicates parents, needs `distinct` + `passDistinctThrough=false` |
| 5 | Lifecycle | `lifecycle.LifecycleLesson` | transient, managed, detached, removed; `persist` vs `merge`; dirty checking; flush modes; first-level cache | 7 removed `save` / `update` / `saveOrUpdate` / `delete` / `load` |
| 6 | HQL / JPQL | `hql.HqlLesson` | parameters, projections, joins, aggregates, paging, bulk update and delete | 5: classic parser, no `listagg`, one `createQuery`. 6 and 7: SQM, `listagg`, `createSelectionQuery` / `createMutationQuery` |
| 7 | Criteria | `criteria.CriteriaLesson` | JPA Criteria with the static metamodel, optional filters, `CriteriaUpdate` | 7: the incubating `Restriction` / `SelectionSpecification` API |
| 8 | Native SQL | `nativequery.NativeQueryLesson` | scalars, entities, `@ConstructorResult`, per-database SQL, `doReturningWork` | 5: raw `NativeQuery` types; 6 and 7: `Object[].class` and typed result mappings |
| 9 | Caching | `caching.CachingLesson` | first-level, second-level (JCache + Caffeine) and query cache, statistics, bulk-update eviction | none (all three pick up `hibernate-jcache` by themselves) |
| 10 | Locking | `locking.LockingLesson` | `@Version`, `OptimisticLockException`, force increment, pessimistic locks and timeouts | 6+: `for no key update` on PostgreSQL. 7: `Timeout` find option, alias in lock clauses, longer exception chain |
| 11 | Batching | `batching.BatchingLesson` | `batch_size`, `order_inserts` / `order_updates`, flush and clear, IDENTITY, `StatelessSession` | 7: `StatelessSession.insert()` no longer batches, use `insertMultiple()` |

## What changed from 5 to 6

- **`javax` to `jakarta`.** Every `javax.persistence` import becomes `jakarta.persistence`, the
  Maven group becomes `org.hibernate.orm`, and the standard settings are
  `jakarta.persistence.jdbc.*`. This alone touches every entity and is why 6 cannot share a
  class path with `javax` libraries.
- **A new query engine.** 6 replaced the classic ANTLR 2 HQL translator, and the "render Criteria
  to JPQL and parse it" path, with SQM (semantic query model): one tree for HQL and Criteria, then
  SQL generated from it. In practice: many more HQL functions (`listagg`, `extract`, `format`,
  window functions, set operations, subqueries in `from`), `join fetch` no longer duplicating
  parents, results read by position, and `createSelectionQuery` / `createMutationQuery` checking
  a query's kind when it is created. Some HQL that 5 accepted is rejected.
- **A new type system.** Mappings are described by a Java type and a JDBC type
  (`@JavaType`, `@JdbcTypeCode`, `SqlTypes`); `@Type` takes a `UserType` class. JSON and XML
  columns are built in. Defaults changed: `Instant` becomes a timestamp with time zone, enums get
  a check constraint (native `enum` on MySQL), implicit sequences are one per entity.
- **Dialects.** One class per database that reads the server version itself, instead of a class
  per version (`PostgreSQL10Dialect`, `MySQL8Dialect`, ...). Usually you stop setting
  `hibernate.dialect` at all.
- **API conveniences.** `SessionFactory.inTransaction` / `fromTransaction`,
  `getSchemaManager()`, typed native queries.

## What changed from 6 to 7

- **Baseline and licence.** Java 17+, Jakarta Persistence 3.2, Apache License 2.0 (5 and 6 are
  LGPL).
- **Removals.** The `Session` methods deprecated in 6 (`save`, `update`, `saveOrUpdate`,
  `delete`, `load`) are gone.
- **JPA 3.2.** `PersistenceConfiguration` (and Hibernate's `HibernatePersistenceConfiguration`)
  for XML-free bootstrapping, `SchemaManager.truncate()`, `FindOption`s such as `Timeout`.
- **Behaviour.** `StatelessSession.insert()` executes at once instead of joining a JDBC batch;
  `insertMultiple()` is the batching call. Lock SQL names the locked alias. The optimistic lock
  exception chain has one more level.
- **New, incubating.** The `Restriction` / `SelectionSpecification` API for type-safe queries
  built from the metamodel. Incubating APIs may still change in a minor release.
- **Tooling.** The metamodel annotation processor is `hibernate-processor`.

## Layout of every module

```
hibernate-N/
  .java-version                 the JDK to build and run with
  pom.xml                       Hibernate, JCache + Caffeine, five JDBC drivers, JUnit 5
  Makefile                      test, test-unit, test-integration, test-regression,
                                test-db, golden, run, run-all, list-mains
  src/main/resources/hibernate.cfg.xml
  src/main/java/com/tutorials/hibernateN/
    model/                      the entities
    dto/                        BookSummary, AuthorStats
    support/                    Db (databases), Library (shared SessionFactory), SampleData,
                                CountingDataSource + JdbcCounts (JDBC counters), SqlLog, Schema
    <lesson>/<Lesson>Lesson.java
  tests/
    unit/                       one test class per lesson (tag "unit")
    integration/                lessons combined; DatabaseIntegrationTest (tags "integration", "database")
    regression/                 golden output (tests/regression/golden/*.txt) and BehaviourRegressionTest
    support/                    Golden, Databases
```

## Databases

Every module runs on H2 in memory by default and on PostgreSQL 17, MySQL 8.4, Oracle 23ai Free
and SQL Server 2022 with `DB=postgresql|mysql|oracle|sqlserver` (environment variable) or
`-Ddb=...` (system property). Connection details come from the same environment variables as the
rest of the repository (`PG_HOST`, `MYSQL_PASSWORD`, `ORACLE_SERVICE`, `MSSQL_USER`, ...) with
the values of `databases/docker-compose.yml` as defaults. Each module uses its own namespace
(`t_hibernate5`, `t_hibernate6`, `t_hibernate7`: a schema on PostgreSQL, a database on MySQL and
SQL Server, a user on Oracle), creates it if missing, and creates and drops only its own tables.

```bash
docker compose -f databases/docker-compose.yml up -d --wait     # from the repository root
cd java/hibernate/hibernate-6
make test-db DB=postgresql
make run-all DB=sqlserver
```

| | Hibernate 5.6 | Hibernate 6.6 | Hibernate 7.4 |
|---|---|---|---|
| Dialect setting | set explicitly (`PostgreSQL10Dialect`, `MySQL8Dialect`, `Oracle12cDialect`, `SQLServer2016Dialect`) | detected (`PostgreSQLDialect`, `MySQLDialect`, `OracleDialect`, `SQLServerDialect`) | detected, same classes as 6 |
| Oracle driver | `ojdbc11` (Java 11) | `ojdbc17` | `ojdbc17` |
| `Instant` on PostgreSQL / Oracle / SQL Server | `timestamp` / `timestamp(6)` / `datetime2` | `timestamptz` / `timestamp(6) with time zone` / `datetimeoffset` | `timestamptz` / `timestamp(9) with time zone` / `datetimeoffset` |
| JSON column | not built in | `jsonb`, `json`, `varchar(max)` on SQL Server | `jsonb`, `json`, `nvarchar(max)` on SQL Server |
| `PESSIMISTIC_WRITE` on PostgreSQL | `for update` | `for no key update` | `for no key update of b1_0` |
| MySQL SEQUENCE ids | emulated with a table | emulated with a table | emulated with a table |
| `delete ... where t.books is empty` on MySQL | fails (error 1093) | fails (error 1093) | fails (error 1093) |

The per-module READMEs have the full tables (URLs, drivers, column types, lock SQL, batch
counts per database).

## How to run

```bash
cd java/hibernate/hibernate-7                     # or hibernate-5, hibernate-6
export JAVA_HOME=/path/to/jdk-21                  # the version in .java-version
make test                                         # unit + integration + regression on H2
make run DEMO=com.tutorials.hibernate7.fetching.FetchingLesson
make run-all                                      # every lesson's main
make test-db DB=oracle                            # the database tests on a real database
```
