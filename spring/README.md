# Spring tutorials: Spring MVC, Spring Boot and Spring AI, one folder per major version

Author: Animesh Kumar Dubey

The same idea as [`java/`](../java/README.md): one folder per major version, each teaching what
that version introduced with commented, runnable code and unit, integration and regression
suites. Within each product every version builds the same small application (a book catalogue,
and for Spring AI a library assistant on top of it), so comparing two folders shows exactly what
the upgrade changes.

| Product | Folder | Version | Java | Tests (unit / integration / regression) |
|---|---|---|---|---|
| [Spring MVC](spring-mvc/README.md) | [`spring-mvc-5`](spring-mvc/spring-mvc-5/README.md) | Spring Framework 5.3.39 | 8 | 40 / 23 / 19 |
| | [`spring-mvc-6`](spring-mvc/spring-mvc-6/README.md) | Spring Framework 6.2.19 | 17 | 41 / 20 / 22 |
| | [`spring-mvc-7`](spring-mvc/spring-mvc-7/README.md) | Spring Framework 7.1.1 | 21 | 51 / 31 / 25 |
| [Spring Boot](spring-boot/README.md) | [`spring-boot-2`](spring-boot/spring-boot-2/README.md) | Spring Boot 2.7.18 | 11 | 32 / 36 / 14 |
| | [`spring-boot-3`](spring-boot/spring-boot-3/README.md) | Spring Boot 3.5.16 | 21 | 26 / 36 / 19 |
| | [`spring-boot-4`](spring-boot/spring-boot-4/README.md) | Spring Boot 4.2.0 | 21 | 22 / 37 / 20 |
| [Spring AI](spring-ai/README.md) | [`spring-ai-1`](spring-ai/spring-ai-1/README.md) | Spring AI 1.1.8 on Boot 3.5.16 | 21 | 54 / 11 / 22 |
| | [`spring-ai-2`](spring-ai/spring-ai-2/README.md) | Spring AI 2.1.0 on Boot 4.2.0 | 21 | 56 / 11 / 24 |

Counts are test methods (a parameterised test counts once); the product READMEs count test runs,
so a few of their numbers are higher.

- **Spring MVC** is plain Spring Framework Web MVC without Boot: a `WebApplicationInitializer`,
  Java configuration and an embedded Tomcat that only the integration tests start. 5 is the
  Java 8 / `javax` baseline, 6 moves to Jakarta EE, `ProblemDetail`, HTTP interface clients and
  `RestClient`, 7 adds API versioning, HTTP service groups, Jackson 3, JSpecify and resilience
  annotations.
- **Spring Boot** wraps the same app in auto-configuration, Actuator, JPA on in-memory H2 and test
  slices: 2.7, then 3.5 (Jakarta, Java 17+, observability, virtual threads, structured logging),
  then 4.2 (modular starters, Jackson 3, API versioning and HTTP service clients from properties).
- **Spring AI** shows `ChatClient`, prompt templates, structured output, advisors, chat memory,
  tool calling, RAG over a `SimpleVectorStore`, ETL and evaluation, then what 2.x changed (tool
  calling in the advisor chain, immutable option builders, session memory, Jackson 3).
  **Every test runs offline** against deterministic fake `ChatModel` and `EmbeddingModel` beans: no
  API key, no provider call.

## Layout of every folder

```
<product>/<product>-<major>/
├── .java-version        the Java major this folder needs (read by CI's setup-java)
├── pom.xml              exact versions, comments on every choice
├── Makefile             test-unit | test-integration | test-regression | test | golden
├── README.md            versions, feature table, one section per feature, upgrade notes
├── src/main/java/com/tutorials/<product><major>/<feature>/   one package per feature
├── src/main/resources/  application.yml (commented) and sample data
└── tests/
    ├── unit/            classes and controllers in isolation (Mockito, standalone MockMvc)
    ├── integration/     the real Spring context over real HTTP on a random port, H2 in memory
    ├── regression/      golden JSON/text responses + named tests for easy-to-break behaviour
    └── support/         golden-file helper, local fake servers
```

`make test` needs no Docker, database server or internet; the only TLS key in the repo
(`spring-boot-3`, SSL bundles) is a self-signed localhost certificate made for the tests.

## Databases

Spring MVC and Spring Boot keep their in-memory default, and also store the books in
PostgreSQL, MySQL, Oracle or SQL Server:

| Product | Data access | How you pick the database |
|---|---|---|
| Spring MVC 5, 6, 7 | `JdbcTemplate` and JPA/Hibernate, both wired by hand (DataSource, EntityManagerFactory, transaction managers) | profiles `memory` (default), `jdbc`, `jpa`, plus `DB=h2|postgresql|mysql|oracle|sqlserver` |
| Spring Boot 2, 3, 4 | Spring Data JPA (Hibernate) and `JdbcTemplate` (2) or `JdbcClient` and `JdbcTemplate` (3, 4), all auto-configured | a profile per database: `application-postgresql.yml` and so on |

`make test-db DB=postgresql|mysql|oracle|sqlserver` in any of those six folders runs the same
data-access tests on that database, started from `databases/docker-compose.yml`. CI:
[`spring-mvc-databases.yml`](../.github/workflows/spring-mvc-databases.yml) and
[`spring-boot-databases.yml`](../.github/workflows/spring-boot-databases.yml). Plain JDBC and
plain Hibernate without Spring are in [`../java/jdbc`](../java/jdbc/README.md) and
[`../java/hibernate`](../java/hibernate/README.md).

## Running

```bash
cd spring/spring-boot/spring-boot-4
JAVA_HOME=/path/to/jdk-21 make test      # or make test-unit, test-integration, test-regression
make golden                              # rewrite golden files after an intended change
```

From this folder, `make test` runs all eight, giving each one `JAVA_HOME_<N>_X64` or
`JAVA_HOME_<N>` when set. CI: [`.github/workflows/spring.yml`](../.github/workflows/spring.yml)
runs each folder on the JDK in its `.java-version`.
