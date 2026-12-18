# Connecting to MongoDB and Redis from Java

Author: Animesh Kumar Dubey

[![coverage (mongodb)](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/mongodb--databases-connect-java.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/mongodb.yml)
[![coverage (redis)](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/redis--databases-connect-java.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/redis.yml)

A Maven module (Java 21) with two lessons: the MongoDB Java sync driver and Jedis for
Redis. Each class has a `demo(PrintStream)` that prints a deterministic walkthrough and a
`main` that runs it, like every runnable file in this repository. SQL databases from Java
are covered elsewhere and are not repeated here:

- plain JDBC and the HikariCP pool: [`../../../java/jdbc`](../../../java/jdbc)
- JPA with Hibernate: [`../../../java/hibernate`](../../../java/hibernate)
- Spring: [`../../../spring/spring-mvc`](../../../spring/spring-mvc) and [`../../../spring/spring-boot`](../../../spring/spring-boot)

| Lesson | What it teaches | File |
|---|---|---|
| MongoDB | `MongoClientSettings` from `MONGODB_URL`, the POJO codec (`Book` with `@BsonCreator`, `BigDecimal` as `Decimal128`), CRUD, `Filters` versus JSON built from text (operator injection), `Pattern.quote` for regex input, an aggregation pipeline, `withTransaction`, `MongoWriteException` / `MongoBulkWriteException` code 11000, pool size with a `ConnectionPoolListener` and virtual threads | [`MongoDbExample.java`](src/main/java/com/tutorials/connect/mongodb/MongoDbExample.java), [`Book.java`](src/main/java/com/tutorials/connect/mongodb/Book.java) |
| Redis | `JedisPool` from `REDIS_URL`, an atomic Lua script with `KEYS`/`ARGV`, binary-safe values, hashes into a record, a pipeline, `MULTI`/`EXEC` without rollback, `WATCH` (`exec()` returns `null`), pool exhaustion, the newer `RedisClient` | [`RedisExample.java`](src/main/java/com/tutorials/connect/redis/RedisExample.java) |

## How it works

**MongoDB.** `MongoClients.create(settings)` returns a thread-safe client that owns a pool
per server; create one per application. The codec registry combines the driver defaults
with `PojoCodecProvider.builder().automatic(true)`, so `getCollection("books", Book.class)`
reads and writes `Book` objects directly. `Filters.eq("title", input)` keeps the input a
value; `Document.parse("{ title: '" + input + "' }")` lets the input close the string and
add `$ne`, and the demo shows it returning every book. Transactions need the replica set
from `docker-compose.yml`: `session.withTransaction(...)` commits or aborts, and every
operation inside must take the `session` argument. `maxSize(2)` in the pool settings and 20
virtual threads show many tasks sharing two connections. Everything lives in the database
`t_connect_java`.

**Redis.** `JedisPool` lends a `Jedis` connection; `close()` (try-with-resources) returns it.
A `Jedis` object is not thread-safe, so each thread borrows its own. The Lua script that adds
a book checks and writes in one atomic step and takes its input only through `KEYS` and
`ARGV`. `MULTI`/`EXEC` runs the queued commands back to back but does not roll back: the
failed command's slot in the reply list holds a `JedisDataException`. With `WATCH`, `exec()`
returns `null` when another client changed the key, and the caller retries. When all
connections are lent, `getResource()` waits `maxWait`, then throws `JedisException`
("Could not get a resource from the pool", caused by `NoSuchElementException`). Every key
starts with `t_connect_java:` and the lesson deletes only those, with `SCAN`.

Jedis 7 deprecated `JedisPool` in favour of `RedisClient`, a single thread-safe client with
an internal pool (no borrowing). The lesson still teaches `JedisPool` because most existing
code uses it, suppresses the deprecation warning on purpose, and shows `RedisClient` in its
last section.

## Jedis compared with Lettuce

Lettuce is the other main Redis client for Java (and the default in Spring Data Redis). It
is not used in this module; the comparison is here so you can choose.

| Topic | Jedis | Lettuce |
|---|---|---|
| model | blocking, one command at a time per connection | Netty based: sync, async (`RedisFuture`) and reactive (Project Reactor) APIs |
| sharing | a `Jedis` is not thread-safe: borrow from `JedisPool`, or use `RedisClient` | one `StatefulRedisConnection` is thread-safe and shared by all threads |
| pool | needed (Commons Pool 2) | usually not; only for blocking commands and transactions |
| transactions | `multi()` on a borrowed connection | `multi()` on a dedicated connection (a shared one would mix threads' commands) |
| dependencies | small | Netty and Reactor |
| when | simple synchronous code | high concurrency, reactive stacks, Spring Boot defaults |

## Run it

From `databases/connect/java`, with JDK 21, Maven, and the containers up (`make up` in `databases/`):

```bash
make run DEMO=com.tutorials.connect.mongodb.MongoDbExample
make run DEMO=com.tutorials.connect.redis.RedisExample
make run-all
MONGODB_URL="mongodb://db:27017/?replicaSet=rs0" make run DEMO=com.tutorials.connect.mongodb.MongoDbExample

make test                      # unit, integration, regression (JUnit 5 tags)
make test DBS=redis            # MongoDB tests are skipped
make golden                    # rewrite ../../tests/regression/golden/connect-java-*.txt
```

Tests are in [`tests/`](tests): `unit` (codec, filters and pipeline rendered to BSON, hash
conversion, pool configuration; no server), `integration` (each lesson against the real
server) and `regression` (golden output, repeatability, and named bugs such as a filter
regressing to JSON text or a `reset` that would flush the shared server). `DBS` works as in
the Python and Node.js suites.

## When to use it

- The sync driver for ordinary blocking code (it works well with virtual threads); the
  Reactive Streams driver only in a reactive stack.
- The POJO codec for plain data classes; `Document` for ad hoc shapes.
- `JedisPool` in existing code, `RedisClient` in new Jedis code, Lettuce when you want one
  shared connection or a reactive API.

## Common mistakes

- A `MongoClient` or `JedisPool` per request instead of one per application.
- Not closing a borrowed `Jedis`: the pool runs dry and `getResource()` starts failing.
- Sharing one `Jedis` between threads.
- JSON strings built from input passed to `Document.parse` or `BasicDBObject.parse`.
- `double` for money in a POJO; use `BigDecimal` (stored as `Decimal128`).
- Expecting `MULTI`/`EXEC` to undo the commands before a failed one.
