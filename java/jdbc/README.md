# JDBC: plain Java and a relational database

Author: Animesh Kumar Dubey

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/jdbc--java-jdbc.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/jdbc.yml)

JDBC (`java.sql`, part of the JDK since 1.1) is how Java talks to a relational database. Spring's
`JdbcTemplate`, Hibernate, jOOQ and MyBatis all sit on top of it, so every problem they solve
(connections, transactions, mapping rows, errors) shows up here first, in plain form. This module
teaches JDBC with no framework at all: one class per lesson, one small running example, and the
same code on five databases.

Every lesson lives in `src/main/java/com/tutorials/jdbc/<topic>/`, has a deterministic
`demo(PrintStream)` and a `main` in the same file, and is covered by unit, integration and
regression tests. By default everything runs on **H2 in memory**, so `make test` and
`make run-all` need nothing installed or running. Pass `DB=postgresql|mysql|oracle|sqlserver` to
run the very same code on a real database (see [Databases](#databases)).

## The running example

One table, `books`, created by `Books.reset` in each database's dialect and seeded with four rows:

| id | title | author | isbn (unique) | price DECIMAL(10,2) | published DATE | stock |
|---|---|---|---|---|---|---|
| 1 | Effective Java | Joshua Bloch | 978-0134685991 | 45.00 | 2018-01-06 | 10 |
| 2 | Java Concurrency in Practice | Brian Goetz | 978-0321349606 | 52.50 | 2006-05-09 | 5 |
| 3 | Clean Code | Robert C. Martin | 978-0132350884 | 39.99 | 2008-08-01 | 7 |
| 4 | Refactoring | Martin Fowler | 978-0134757599 | 47.25 | 2018-11-20 | 0 |

`stock` is there for lesson 4, which moves copies between books in a transaction. A row maps to
the record `common.Book` (`BigDecimal` price, `LocalDate` date, `null` for SQL NULL).

## Lessons

| # | Lesson | Package / main class | What it shows | Tests |
|---|---|---|---|---|
| 1 | DriverManager vs DataSource | `connections.ConnectionsExample` | JDBC URLs for all five databases, driver loading through the ServiceLoader (no `Class.forName`), why applications use a `DataSource`, try-with-resources and the closing order | `ConnectionsExampleTest`, `DatabasesTest` |
| 2 | Statement vs PreparedStatement | `statements.StatementsExample` | SQL injection on a `Statement` (a crafted title returns every row) and the fix; `setNull`, `setBigDecimal`, `setObject` with `LocalDate` | `StatementsExampleTest` |
| 3 | ResultSet | `resultsets.ResultSetExample` | `next()`, getters and `wasNull()`, labels vs indexes, a `RowMapper` to records, scrollable and updatable result sets per database, fetch size | `ResultSetExampleTest` |
| 4 | Transactions | `transactions.TransactionsExample` | auto-commit off, commit, rollback, savepoints, isolation levels per database, an atomic stock move, lock ordering against deadlocks | `TransactionsExampleTest`, `ConcurrentStockIntegrationTest` |
| 5 | Batch inserts | `batch.BatchExample` | `addBatch` / `executeBatch`, chunking, return counts (-2, -3), `rewriteBatchedStatements`, `reWriteBatchedInserts`, `useBulkCopyForBatchInsert`, generated keys from a batch | `BatchExampleTest` |
| 6 | Generated keys | `generatedkeys.GeneratedKeysExample` | identity columns on each database, `RETURN_GENERATED_KEYS` vs a column-name array (needed by Oracle) | `GeneratedKeysExampleTest` |
| 7 | CallableStatement | `callable.CallableExample` | a procedure with IN and OUT parameters and a function on every database, `{call ...}` and `{? = call ...}`, H2's Java aliases | `CallableExampleTest` |
| 8 | Metadata | `metadata.MetadataExample` | `DatabaseMetaData` (product, driver, features, tables, columns, keys) and `ResultSetMetaData`, identifier case | `MetadataExampleTest` |
| 9 | Connection pooling | `pooling.PoolingExample` | HikariCP: why pool, pool size, connection timeout, leak detection, reuse under concurrency, per-database data source properties | `PoolingExampleTest` |
| 10 | Error handling | `errors.ErrorHandlingExample` | the `SQLException` chain, SQLState vs vendor code for a unique-key violation on each database, `SQLIntegrityConstraintViolationException`, retrying deadlocks and serialization failures | `ErrorHandlingExampleTest` |

Shared code (not a lesson): `common.Databases` (everything that differs per database),
`common.Book` and `common.Books` (the table, its seed rows and the row mapping).

The integration suite runs the lessons together on the selected database
(`BookstoreIntegrationTest`, `ConcurrentStockIntegrationTest`, `DemosIntegrationTest`). The
regression suite pins every demo's H2 output in `tests/regression/golden/` (`GoldenOutputTest`)
and has named tests for easy-to-reintroduce bugs (`BehaviourRegressionTest`).

## 1. DriverManager vs DataSource

```java
// Old style: URL and password at the call site, a new physical connection every time.
try (Connection conn = DriverManager.getConnection(url, user, password)) { ... }

// Application style: configured once, handed to the code that needs connections.
DataSource ds = db.dataSource();            // PGSimpleDataSource, MysqlDataSource, ... or a pool
try (Connection conn = ds.getConnection();
     PreparedStatement ps = conn.prepareStatement("SELECT title FROM books WHERE stock > ?")) {
    ps.setInt(1, 5);
    try (ResultSet rs = ps.executeQuery()) { while (rs.next()) { ... } }
}   // closed in reverse order: ResultSet, PreparedStatement, Connection
```

- **Driver loading.** Each driver jar lists its `java.sql.Driver` in
  `META-INF/services/java.sql.Driver`; `DriverManager` loads them all through the ServiceLoader.
  `Class.forName("org.postgresql.Driver")` has not been needed since JDBC 4.0 (Java 6).
  `DriverManager.getConnection` offers the URL to each driver in turn (`Driver.connect` returns
  null for a URL that is not its own); a URL nobody accepts fails with SQLState `08001`, "No
  suitable driver".
- **Why a DataSource.** Configuration lives in one place, tests can pass an H2 one, a pool
  (lesson 9) drops in without changing callers, and frameworks (Spring, Hibernate) take one.
- **Closing.** Always try-with-resources, for statements and result sets too. Closing the connection
  closes the statements you forgot (HikariCP does it when the connection goes back to the pool),
  but until then each of them keeps its fetched rows in memory or a cursor open on the server.

## 2. Statement vs PreparedStatement

```java
// VULNERABLE: the input becomes part of the SQL.
"SELECT title FROM books WHERE title = '" + title + "'"
// title = x' OR '1'='1  ->  ... WHERE title = 'x' OR '1'='1'   -> every row

// SAFE: the input is sent as a value.
PreparedStatement ps = conn.prepareStatement("SELECT title FROM books WHERE title = ?");
ps.setString(1, title);
```

- Use `PreparedStatement` for every statement with a value in it; plain `Statement` only for
  fixed DDL. An apostrophe in ordinary data ("Don't Make Me Think") already breaks the
  concatenated version.
- `?` stands for a value, never for a table or column name (`ORDER BY ?` sorts by a constant).
- NULL: `setNull(i, Types.VARCHAR)`. Dates: `setObject(i, LocalDate)` and
  `getObject(col, LocalDate.class)` (JDBC 4.2), which do not shift with the JVM's time zone.
  Money: `setBigDecimal`, never `double`.

## 3. ResultSet

- A result set starts before the first row; `while (rs.next())` is the loop.
- Primitive getters return 0 for NULL: call `wasNull()` right after `getInt` / `getDouble`.
- Read by label (`rs.getString("title")`, the `AS` alias if there is one) in application code;
  indexes are 1-based and break when the select list changes.
- Map each row to an object immediately (`RowMapper<T>`, the same idea as Spring's) and close the
  result set.
- Scrollable and updatable result sets: request them when creating the statement and check what
  you got (`rs.getType()`, `rs.getConcurrency()`). See the differences table below.
- Fetch size: PostgreSQL and MySQL read the whole result into memory by default. PostgreSQL
  streams with `setFetchSize(n)` only inside a transaction on a forward-only result set; MySQL
  needs `useCursorFetch=true`. Oracle fetches 10 rows per round trip by default.

## 4. Transactions

```java
conn.setAutoCommit(false);
try {
    take.executeUpdate();   // UPDATE books SET stock = stock - ? WHERE isbn = ? AND stock >= ?
    give.executeUpdate();   // UPDATE books SET stock = stock + ? WHERE isbn = ?
    conn.commit();
} catch (Throwable e) {         // every failure, not only a SQLException
    conn.rollback();
    throw e;
} finally {
    conn.setAutoCommit(true);   // a pooled connection goes back in this state
}
```

- `setAutoCommit(true)` commits the open transaction. So every failure must roll back before it:
  with `catch (SQLException e)` alone, a `NullPointerException` between the two updates would
  commit the first one. `inTransaction` also covers a rollback that fails: it then leaves auto-commit
  off, and the caller still gets the first error, with the failed rollback as a suppressed one.
- In auto-commit mode the demo's "move 2 copies to a missing book" loses the 2 copies; in a
  transaction it rolls back.
- Savepoints: `Savepoint sp = conn.setSavepoint("after_first"); ... conn.rollback(sp);`.
- Deadlocks: two transactions moving stock in opposite directions lock the same two rows in
  opposite order. `moveStock` always updates the rows in ISBN order, so it cannot deadlock with
  itself (`ConcurrentStockIntegrationTest` runs 40 opposite moves on 8 threads).
- DDL commits implicitly on MySQL, Oracle and H2; PostgreSQL and SQL Server can roll DDL back.

## 5. Batch inserts

```java
conn.setAutoCommit(false);
for (Book b : books) { bind(ps, b); ps.addBatch(); if (++n % 500 == 0) ps.executeBatch(); }
ps.executeBatch();
conn.commit();
```

- Counts: the row count, `SUCCESS_NO_INFO` (-2, typical after a driver rewrite; treat as success)
  or `EXECUTE_FAILED` (-3, inside a `BatchUpdateException`).
- Driver flags (passed as connection properties in the lesson): MySQL
  `rewriteBatchedStatements=true`, PostgreSQL `reWriteBatchedInserts=true`, SQL Server
  `useBulkCopyForBatchInsert=true`. Oracle and H2 batch well by default.
- Generated keys from a batch work on H2, PostgreSQL, MySQL and Oracle. Microsoft's driver does
  not return keys after `executeBatch()`; the lesson falls back to row-by-row inserts there
  (a multi-row `INSERT ... OUTPUT INSERTED.id` is the set-based alternative).

## 6. Generated keys

```java
PreparedStatement ps = conn.prepareStatement(INSERT, new String[] {"id"});   // portable
ps.executeUpdate();
try (ResultSet keys = ps.getGeneratedKeys()) { keys.next(); long id = keys.getLong(1); }
```

With `Statement.RETURN_GENERATED_KEYS` instead, what comes back depends on the driver: H2 `ID`,
PostgreSQL every column of the new row, MySQL `GENERATED_KEY`, SQL Server `GENERATED_KEYS`,
Oracle the `ROWID` (not the id). Name the column, and read the key by index.

## 7. CallableStatement

```java
CallableStatement cs = conn.prepareCall("{call raise_price(?, ?, ?)}");   // procedure
cs.setString(1, isbn); cs.setBigDecimal(2, BigDecimal.TEN);
cs.registerOutParameter(3, Types.DECIMAL, 2);
cs.execute();
BigDecimal newPrice = cs.getBigDecimal(3);

CallableStatement fn = conn.prepareCall("{? = call book_value(?)}");       // function
```

- H2 has no procedural language: a routine is a static Java method,
  `CREATE ALIAS raise_price FOR 'com.tutorials.jdbc.callable.CallableExample.raisePriceH2'`.
  H2 passes the calling `Connection` as the first argument. H2 has no OUT parameters, so there
  `raise_price` is a function called with `{? = call raise_price(?, ?)}`.
- PostgreSQL needs `escapeSyntaxCallMode=callIfNoReturn` to `CALL` a procedure (the default turns
  `{call}` into `SELECT * FROM`); OUT parameters in procedures need PostgreSQL 14+.
- MySQL functions must declare `READS SQL DATA` (or `DETERMINISTIC` / `NO SQL`) when binary
  logging is on. SQL Server procedures use `OUTPUT` parameters and `SET NOCOUNT ON`; scalar
  functions are called with their schema (`dbo.book_value`).
- Register DECIMAL OUT parameters with a scale, or SQL Server returns 4 decimals.
- The formula is `price * (100 + ?) / 100`: with `price * (1 + ? / 100)` H2 treated `? / 100` as
  integer division and the 10% raise became 0% (pinned by `BehaviourRegressionTest`).

## 8. Metadata

`DatabaseMetaData` describes the database (product, driver, supported features) and its catalog
(`getTables`, `getColumns`, `getPrimaryKeys`, `getIndexInfo`); `ResultSetMetaData` describes a
query's columns (label, SQL type, Java class). Unquoted identifiers are stored upper case on H2
and Oracle, lower case on PostgreSQL and as written on MySQL and SQL Server, so ask
`storesUpperCaseIdentifiers()` before looking a table up. MySQL calls databases catalogs; Oracle
calls users schemas; pass `conn.getCatalog()` and `conn.getSchema()`.

## 9. Connection pooling with HikariCP

```java
HikariConfig c = new HikariConfig();
c.setJdbcUrl(url); c.setUsername(user); c.setPassword(password);
c.setMaximumPoolSize(3); c.setMinimumIdle(3);   // fixed-size pool, as HikariCP recommends
c.setConnectionTimeout(500);                    // getConnection() waits at most 500 ms
c.setLeakDetectionThreshold(2000);              // warn when a connection is out longer than 2 s
c.addDataSourceProperty("cachePrepStmts", "true");   // MySQL
try (HikariDataSource pool = new HikariDataSource(c)) { ... pool.getConnection() ... }
```

- Opening a connection costs a TCP (and TLS) handshake, authentication and server memory; a pool
  keeps a few open and lends them out. `close()` returns the connection.
- Small pools are faster than big ones: a database runs only as many queries at once as it has
  cores and disks. The demo serves 24 queries from 8 threads with 3 connections.
- An exhausted pool fails after `connectionTimeout` with `SQLTransientConnectionException`.
- Leak detection logs a warning with the borrower's stack trace (on stderr in this module).
- Per database: MySQL `cachePrepStmts`, `prepStmtCacheSize`, `prepStmtCacheSqlLimit`,
  `useServerPrepStmts`; Oracle `oracle.jdbc.implicitStatementCacheSize`. PostgreSQL and SQL
  Server need nothing for this demo.

## 10. Error handling

- `getSQLState()`: the standard five-character code; class `23` is an integrity constraint
  violation, `40` a transaction rollback, `08` a connection error.
- `getErrorCode()`: the vendor's number. Classify by both, not by exception class: PostgreSQL's
  `PSQLException` and SQL Server's `SQLServerException` are not
  `SQLIntegrityConstraintViolationException`s.
- `SQLException` is `Iterable<Throwable>`: it walks `getNextException()` (PostgreSQL, H2 batches)
  and `getCause()` (MySQL).
- Retry the whole transaction (not one statement) on serialization failures and deadlocks, a few
  times, with a growing jittered delay; never retry a constraint violation.

## Databases

### What was added

- `common/Databases.java`: one enum constant per database with its JDBC URL, credentials, the
  vendor's `DataSource` class, the `books` DDL, the session-id query, the batch flag and the pool
  properties. Every lesson asks it for connections, so the lesson code is identical everywhere.
- All five drivers and HikariCP in `pom.xml`; `make test-db DB=...`, `make run ... DB=...`.
- Tests tagged `database` (the integration suite) that run against the selected database.

### Selecting a database

`Databases.current()` reads the system property `db` (`-Ddb=mysql`), then the environment
variable `DB`, and falls back to H2. Hosts, ports and passwords come from environment variables,
with the values of `databases/docker-compose.yml` as defaults:

| DB | Driver (Maven artifact) | JDBC URL used | User / password (environment variables) |
|---|---|---|---|
| `h2` (default) | `com.h2database:h2` 2.5.252, `org.h2.Driver` | `jdbc:h2:mem:tutorial;DB_CLOSE_DELAY=-1` | `sa` / empty |
| `postgresql` | `org.postgresql:postgresql` 42.7.15, `org.postgresql.Driver` | `jdbc:postgresql://localhost:5432/tutorial?currentSchema=t_jdbc&escapeSyntaxCallMode=callIfNoReturn` | `PG_USER` / `PG_PASSWORD` (tutorial / tutorial); also `PG_HOST`, `PG_PORT`, `PG_DATABASE` |
| `mysql` | `com.mysql:mysql-connector-j` 26.10.0, `com.mysql.cj.jdbc.Driver` | `jdbc:mysql://localhost:3306/t_jdbc?createDatabaseIfNotExist=true` | `MYSQL_USER` / `MYSQL_PASSWORD` (root / tutorial); also `MYSQL_HOST`, `MYSQL_PORT` |
| `oracle` | `com.oracle.database.jdbc:ojdbc11` 23.26.4.0.0, `oracle.jdbc.OracleDriver` | `jdbc:oracle:thin:@//localhost:1521/FREEPDB1` | user `t_jdbc`, password `ORACLE_PASSWORD` (tutorial); created by `ORACLE_USER` (system); also `ORACLE_HOST`, `ORACLE_PORT`, `ORACLE_SERVICE` |
| `sqlserver` | `com.microsoft.sqlserver:mssql-jdbc` 13.6.3.jre11, `com.microsoft.sqlserver.jdbc.SQLServerDriver` | `jdbc:sqlserver://localhost:1433;encrypt=true;trustServerCertificate=true;databaseName=t_jdbc` | `MSSQL_USER` / `MSSQL_PASSWORD` (sa / Tutorial_Pass1); also `MSSQL_HOST`, `MSSQL_PORT` |

The servers are shared with the other tutorials, so this module keeps its objects in its own
namespace `t_jdbc`: a schema on PostgreSQL, a database on MySQL and SQL Server, a user (an Oracle
schema is a user) on Oracle. `Databases.connect()` creates it on first use; every lesson drops and
recreates only its own `books` table (and the two routines of lesson 7), so all runs are
repeatable. `trustServerCertificate=true` accepts the container's self-signed certificate; never
use it against a production server.

### Running against each database

Start the databases from the repository root (`docker compose -f databases/docker-compose.yml up -d --wait`),
then, from `java/jdbc`:

```bash
make test-db DB=postgresql      # the integration tests (tag "database") on PostgreSQL
make test-db DB=mysql
make test-db DB=oracle
make test-db DB=sqlserver

make run-all DB=oracle          # every lesson's main on Oracle
make run DEMO=com.tutorials.jdbc.batch.BatchExample DB=mysql
make test DB=sqlserver          # unit + regression on H2, integration on SQL Server
```

Without make: `mvn -q compile dependency:build-classpath -Dmdep.outputFile=target/classpath.txt -Dmdep.includeScope=runtime`,
then `java -Ddb=postgresql -cp target/classes:$(cat target/classpath.txt) com.tutorials.jdbc.callable.CallableExample`.

### Differences between the databases

| | H2 | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|---|
| Identity column | `GENERATED BY DEFAULT AS IDENTITY` | same (or `BIGSERIAL`) | `AUTO_INCREMENT` | `GENERATED BY DEFAULT AS IDENTITY` (12c+) | `IDENTITY(1,1)` |
| Exact decimal / integer types | `DECIMAL`, `BIGINT`, `INT` | `NUMERIC`, `BIGINT`, `INTEGER` | `DECIMAL`, `BIGINT`, `INT` | `NUMBER(p,s)` for all | `DECIMAL`, `BIGINT`, `INT` |
| `DATE` | date only | date only | date only | date and time of day | date only |
| Strings | `VARCHAR` | `VARCHAR` | `VARCHAR` | `VARCHAR2` (empty string is NULL) | `NVARCHAR` for Unicode; match the column to `setString`'s NVARCHAR |
| Namespace used here | private in-memory database | schema `t_jdbc` | database `t_jdbc` | user `t_jdbc` | database `t_jdbc` |
| Unquoted identifiers stored | UPPER | lower | as written | UPPER | as written |
| Default isolation | READ COMMITTED | READ COMMITTED | REPEATABLE READ | READ COMMITTED | READ COMMITTED |
| Isolation levels supported | all four | all four | all four | READ COMMITTED, SERIALIZABLE | all four (plus SNAPSHOT) |
| DDL inside a transaction | commits implicitly | rolls back | commits implicitly | commits implicitly | rolls back |
| Updatable scrollable result set | scroll-insensitive | scroll-insensitive | scroll-insensitive | insensitive and sensitive | scroll-sensitive only |
| Default fetch size | 100 | 0 (all rows) | 0 (all rows) | 10 | adaptive buffering |
| Batch flag | none | `reWriteBatchedInserts` | `rewriteBatchedStatements` | none | `useBulkCopyForBatchInsert` |
| Keys after `executeBatch()` | yes | yes | yes | yes (with column names) | no |
| `RETURN_GENERATED_KEYS` returns | `ID` | every column | `GENERATED_KEY` | `ROWID` | `GENERATED_KEYS` |
| Stored routines | Java methods via `CREATE ALIAS`, no OUT parameters | PL/pgSQL procedures and functions | SQL/PSM procedures and functions | PL/SQL | T-SQL, `OUTPUT` parameters |
| Unique violation (SQLState / code) | 23505 / 23505 | 23505 / 0 | 23000 / 1062 | 23000 / 1 (ORA-00001) | 23000 / 2627 or 2601 |
| Exception type for it | `SQLIntegrityConstraintViolationException` | `PSQLException` | `SQLIntegrityConstraintViolationException` | `SQLIntegrityConstraintViolationException` | `SQLServerException` |
| Batch with a failing row | later rows still run | whole batch fails | later rows still run | stops at the failing row | later rows still run |
| Deadlock / serialization failure | 40001 | 40P01 / 40001 | 40001 (1213) | ORA-00060 / ORA-08177 | 40001 (1205) |

## How to run

Use the JDK named in `.java-version` (21):

```bash
export JAVA_HOME=/path/to/jdk-21
make test               # unit + integration + regression (all on H2 unless DB is set)
make test-unit          # one test class per lesson, always H2
make test-integration   # lessons combined, on H2 or on DB
make test-regression    # golden demo output on H2 + named bug regressions
make test-db DB=oracle  # the "database" tests against a real database
make golden             # rewrite tests/regression/golden/*.txt, then review the diff
```

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/` (on H2). From this folder:

```bash
make run DEMO=com.tutorials.jdbc.statements.StatementsExample            # one example, on H2
make run DEMO=com.tutorials.jdbc.statements.StatementsExample DB=mysql   # the same on MySQL
make run-all                # every example on H2; stops at the first failure
make run-all DB=postgresql  # every example on PostgreSQL
make list-mains             # the classes run-all runs
```

The pooling demo takes a little over two seconds: it holds a connection past the leak-detection
threshold on purpose, and HikariCP's warning (with a stack trace) appears on stderr.

### Main class per lesson

| Lesson | Main class |
|---|---|
| 1. DriverManager vs DataSource | `com.tutorials.jdbc.connections.ConnectionsExample` |
| 2. Statement vs PreparedStatement | `com.tutorials.jdbc.statements.StatementsExample` |
| 3. ResultSet | `com.tutorials.jdbc.resultsets.ResultSetExample` |
| 4. Transactions | `com.tutorials.jdbc.transactions.TransactionsExample` |
| 5. Batch inserts | `com.tutorials.jdbc.batch.BatchExample` |
| 6. Generated keys | `com.tutorials.jdbc.generatedkeys.GeneratedKeysExample` |
| 7. CallableStatement | `com.tutorials.jdbc.callable.CallableExample` |
| 8. Metadata | `com.tutorials.jdbc.metadata.MetadataExample` |
| 9. Connection pooling | `com.tutorials.jdbc.pooling.PoolingExample` |
| 10. Error handling | `com.tutorials.jdbc.errors.ErrorHandlingExample` |

## Common mistakes

- Building SQL with `+` and user input (lesson 2).
- Forgetting `wasNull()` after a primitive getter, or comparing `BigDecimal`s with `equals`
  across databases (Oracle returns `1.5` for `1.50`; compare with `compareTo` or normalise the scale).
- Several related updates in auto-commit mode, or a transaction that does not restore auto-commit
  before the connection goes back to the pool (lesson 4).
- Locking rows in different orders in different code paths (deadlocks).
- `RETURN_GENERATED_KEYS` on Oracle (you get a ROWID).
- Closing a pool while transactions still run: the server keeps the open transaction and its
  locks until the socket dies.
- A big pool "for performance".
- Catching `SQLIntegrityConstraintViolationException` only: two of the five drivers never throw it.
