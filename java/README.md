# Java 8 to 26: what every release added

Author: Animesh Kumar Dubey

One folder per Java release, `java-8` to `java-26`. Each folder is a small Maven project that
teaches what that release added to the language, the core libraries and the JVM: one package per
feature with a commented, runnable example, a README section per feature (what it is, the problem
it solves, a snippet, when to use it, common mistakes) and the same three test suites as the rest
of this repo. Open two neighbouring folders side by side and the difference is exactly what that
release changed.

| Folder | Released | LTS | Headline features | Tests (unit / integration / regression) |
|---|---|---|---|---|
| [`java-8`](java-8/README.md) | Mar 2014 | yes | lambdas, streams, `Optional`, `java.time`, default methods, `CompletableFuture` | 113 / 12 / 77 |
| [`java-9`](java-9/README.md) | Sep 2017 | | modules (JPMS), `List.of`, stream and `Optional` additions, `Flow`, `ProcessHandle`, `VarHandle`, `StackWalker` | 55 / 19 / 65 |
| [`java-10`](java-10/README.md) | Mar 2018 | | `var`, `copyOf`, unmodifiable collectors, `orElseThrow()`, AppCDS | 41 / 22 / 33 |
| [`java-11`](java-11/README.md) | Sep 2018 | yes | `HttpClient`, new `String` methods, `Files.readString`, single-file source launch | 77 / 15 / 47 |
| [`java-12`](java-12/README.md) | Mar 2019 | | `Collectors.teeing`, `String.indent/transform`, compact numbers, switch expressions (preview) | 51 / 8 / 36 |
| [`java-13`](java-13/README.md) | Sep 2019 | | text blocks (preview), `yield` (preview), zip file systems, `ByteBuffer` bulk access | 43 / 8 / 38 |
| [`java-14`](java-14/README.md) | Mar 2020 | | switch expressions, helpful NPEs, JFR streaming, records and `instanceof` patterns (preview) | 66 / 13 / 37 |
| [`java-15`](java-15/README.md) | Sep 2020 | | text blocks, hidden classes, EdDSA, sealed classes (preview) | 76 / 11 / 35 |
| [`java-16`](java-16/README.md) | Mar 2021 | | records, `instanceof` patterns, `Stream.toList`, `mapMulti`, Unix-domain sockets | 73 / 13 / 35 |
| [`java-17`](java-17/README.md) | Sep 2021 | yes | sealed classes, `RandomGenerator`, `HexFormat`, deserialization filters, strong encapsulation | 67 / 20 / 35 |
| [`java-18`](java-18/README.md) | Mar 2022 | | UTF-8 by default, simple web server, `@snippet` in Javadoc, address resolution SPI | 91 / 8 / 40 |
| [`java-19`](java-19/README.md) | Sep 2022 | | virtual threads and record patterns (preview), structured concurrency (incubator), `Future.state` | 84 / 6 / 47 |
| [`java-20`](java-20/README.md) | Mar 2023 | | scoped values (incubator), record patterns and virtual threads (2nd preview), named regex groups | 87 / 10 / 47 |
| [`java-21`](java-21/README.md) | Sep 2023 | yes | virtual threads, record patterns, pattern matching for switch, sequenced collections | 95 / 13 / 51 |
| [`java-22`](java-22/README.md) | Mar 2024 | | unnamed variables, Foreign Function & Memory API, multi-file source launch, gatherers (preview) | 67 / 10 / 39 |
| [`java-23`](java-23/README.md) | Sep 2024 | | Markdown doc comments, generational ZGC by default, primitive patterns (preview) | 88 / 17 / 42 |
| [`java-24`](java-24/README.md) | Mar 2025 | | stream gatherers, class-file API, ML-KEM and ML-DSA, no pinning on `synchronized` | 113 / 35 / 54 |
| [`java-25`](java-25/README.md) | Sep 2025 | yes | compact source files, module imports, flexible constructors, scoped values, KDF API | 110 / 16 / 56 |
| [`java-26`](java-26/README.md) | Mar 2026 | | final means final (warnings), HTTP/3 client, AOT cache with any GC, lazy constants (preview) | 83 / 17 / 39 |

Counts are test methods (a parameterised test counts once). Each folder's README has the full
feature table with JEP numbers and the status of every feature in that release: **Standard**,
**Preview** (with which round), **Incubator**, or **JVM / tooling**.

## Databases: JDBC and Hibernate

These are not release folders: they teach database access from plain Java, with no Spring.
Each runs on H2 in memory by default and on PostgreSQL, MySQL, Oracle and SQL Server with
`make test-db DB=<db>` / `make run-all DB=<db>` (start them with `make -C ../databases up`).

| Folder | What | Java |
|---|---|---|
| [`jdbc`](jdbc/README.md) | Plain JDBC in ten lessons: DriverManager vs DataSource, PreparedStatement and SQL injection, ResultSet, transactions and savepoints, batches, generated keys, CallableStatement, metadata, HikariCP, error codes | 21 |
| [`hibernate`](hibernate/README.md) | Plain Hibernate ORM with its own SessionFactory, one module per major version: [`hibernate-5`](hibernate/hibernate-5/README.md) (5.6, javax), [`hibernate-6`](hibernate/hibernate-6/README.md) (6.6, Jakarta 3.1), [`hibernate-7`](hibernate/hibernate-7/README.md) (7.4, Jakarta 3.2); 11 lessons each | 11 / 17 / 21 |

MongoDB and Redis from plain Java (sync driver, Jedis) are in
[`../databases/connect/java`](../databases/connect/java). The same book example with Spring is in
[`../spring`](../spring/README.md). CI: `jdbc.yml` and `hibernate.yml`.

## How every folder is laid out

```
java-<N>/
├── .java-version            the JDK this folder needs (read by CI's setup-java)
├── pom.xml                  release flag = N, JUnit 5; enable-preview only where previews exist
├── Makefile                 test-unit | test-integration | test-regression | test | golden
│                            | run DEMO=<class> | run-all | list-mains
├── README.md                feature table, one section per feature, upgrade notes
├── src/main/java/com/tutorials/java<N>/<feature>/   one package per feature
│                            every example: small static methods + demo(PrintStream) + main
├── samples/                 small source trees that tests compile or launch for real
│                            (modules, source launch, javadoc @snippet / Markdown, instance main)
└── tests/
    ├── unit/                one class per feature, normal + edge + error paths
    ├── integration/         features together in a small scenario; child JVMs and ToolProvider
    │                        runs for tooling and JVM features (CDS, ZGC, source launch, javadoc)
    ├── regression/          GoldenOutputTest (every demo vs golden/<name>.txt)
    │                        + BehaviourRegressionTest (named tests for easy-to-break behaviour)
    └── support/             Golden helper, process and compiler helpers
```

## Running a version

Use the JDK in the folder's `.java-version`. The release flag stops newer APIs from creeping in,
and preview features only compile and run on exactly that JDK.

```bash
cd java/java-21
JAVA_HOME=/path/to/jdk-21 make test        # unit, integration, regression
make test-unit                             # one suite
make golden                                # rewrite the golden files after an intended change
make run DEMO=com.tutorials.java21.virtualthreads.VirtualThreadsExample   # one demo
```

Folders with previews add `--enable-preview` to javac and to the test JVM, so add it when you run
one of their demos by hand. From here, `make test-21` runs one version and `make test` runs every
version, giving each one `JAVA_HOME_<N>_X64` or `JAVA_HOME_<N>` when that variable is set.

## Running the examples

Every example class has its own `main`, so each tutorial runs on its own. In a version folder,
`make run DEMO=com.tutorials.java<N>.<package>.<Class>` compiles and runs one example,
`make run-all` compiles once and runs every class with a `public static void main` under
`src/main/java` (printing `==> <class>` before each and stopping at the first failure), and
`make list-mains` lists them. Both start the JVM with the same flags the pom gives the test JVM
(`JAVA_FLAGS` in that folder's Makefile: `--enable-preview`, `--add-modules`, ...), so preview
and incubator demos need nothing extra. Each folder's README has a "How to run" section with the
plain `mvn -q compile && java ... -cp target/classes <class>` command and a table of every
feature's main class. From here, `make run-all-21` runs one version's examples and `make run-all`
runs every version's, choosing each JDK the same way as `make test`.

## Previews and incubators

A preview feature is complete but may still change, so it is only switched on with
`--enable-preview` and only on the JDK it shipped in. These folders keep each preview in its own
package, mark it in its Javadoc, its README row and its demo output, and pin its exact API for
that round. Following one feature across folders shows how it evolved, for example structured
concurrency from the incubator in 19 to the sixth preview in 26, or string templates from
preview in 21 and 22 to withdrawn in 23. Several folders with previews also have a `no-preview`
Maven profile (`mvn test -Pno-preview`) that builds only the standard features.

## Continuous integration

[`.github/workflows/java-versions.yml`](../.github/workflows/java-versions.yml) runs every folder
on its own JDK: Eclipse Temurin where it publishes that release (8, 11 and 16 to 26) and Azul Zulu
for 9, 10 and 12 to 15, which Temurin never built. Unit, integration and regression run as
separate steps, as in the rest of the repo.
