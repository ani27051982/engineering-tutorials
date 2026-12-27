# Java 16: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-16.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

**Released:** 16 March 2021 · **LTS:** no (non-LTS, six-month release; the next LTS was Java 17)

Java 16 made **records** and **pattern matching for `instanceof`** standard, sent **sealed classes**
into a second preview, added **Unix-domain socket channels**, **`Stream.toList()`** and **`mapMulti`**,
switched the JDK to **strong encapsulation by default**, started warning about synchronization on
**value-based classes**, and made **jpackage** a standard tool. It also incubated the **Vector API** and
the **Foreign Linker API**.

Every feature below has its own package under `src/main/java/com/tutorials/java16/`, a runnable `demo`,
unit tests, and a golden file that pins the demo output.

## Features

| Feature | JEP / API | Status | Package | Tests |
|---|---|---|---|---|
| Records | JEP 395 | Standard | `records` | `RecordsExampleTest`, `ImportPipelineIntegrationTest`, `BehaviourRegressionTest`, golden |
| Pattern matching for `instanceof` | JEP 394 | Standard | `patternmatching` | `PatternMatchingExampleTest`, `CompilerAndJvmIntegrationTest`, golden |
| Sealed classes | JEP 397 | **Preview (2nd)** | `sealedclasses` | `SealedClassesExampleTest`, `ImportPipelineIntegrationTest`, golden |
| `Stream.toList()`, `mapMulti` (+ primitive variants) | API | Standard | `streams` | `StreamsExampleTest`, `ImportPipelineIntegrationTest`, golden |
| Unix-domain socket channels, `SO_PEERCRED` | JEP 380 | Standard | `unixsockets` | `UnixSocketsExampleTest`, `UnixSocketServiceIntegrationTest`, golden |
| Strongly encapsulate JDK internals by default | JEP 396 | Standard (behaviour change) | `encapsulation` | `EncapsulationExampleTest`, `CompilerAndJvmIntegrationTest`, `BehaviourRegressionTest`, golden |
| `InvocationHandler.invokeDefault` | API | Standard | `proxies` | `ProxiesExampleTest`, golden |
| Day periods: pattern letter `B`, `appendDayPeriodText` | API | Standard | `dayperiods` | `DayPeriodsExampleTest`, golden |
| Warnings for value-based classes | JEP 390 | Standard (javac lint + JVM diagnostic) | `valuebased` | `ValueBasedExampleTest`, `CompilerAndJvmIntegrationTest`, golden |
| `HttpRequest.newBuilder(request, filter)`, `BodyPublishers.concat` | API | Standard | `httpclient` | `HttpClientExampleTest`, `HttpClientIntegrationTest`, golden |
| `Objects.checkIndex(long, long)`, `Reference.refersTo`, absolute bulk `put`, hidden-class data | API | Standard | `smallapis` | `SmallApisExampleTest`, golden |
| Packaging tool (jpackage) | JEP 392 | Standard tool | `jvmchanges` | `CompilerAndJvmIntegrationTest` |
| Vector API | JEP 338 | Incubator (1st) | `jvmchanges` (module check only) | `JvmChangesExampleTest` |
| Foreign Linker API / Foreign-Memory Access API | JEP 389 / JEP 393 | Incubator | `jvmchanges` (module check only) | `JvmChangesExampleTest` |
| ZGC concurrent thread-stack processing | JEP 376 | JVM | JVM / tooling, no code | – |
| Elastic Metaspace | JEP 387 | JVM | JVM / tooling, no code | – |
| Alpine Linux port, Windows/AArch64 port | JEP 386, JEP 388 | Ports | JVM / tooling, no code | – |
| C++14, Git, GitHub for OpenJDK | JEP 347, 357, 369 | JDK development | no code (affects JDK contributors) | – |

## Records (JEP 395, standard)

**What:** `record Point(int x, int y) {}`: a final class with private final fields, the canonical
constructor, accessors, and component-based `equals`/`hashCode`/`toString`.
**Problem solved:** data carriers without boilerplate, and a clear statement that the state is exactly
the components.

```java
public record User(String email, String display) {
    public User {                                   // compact canonical constructor
        Objects.requireNonNull(email, "email");
        email = email.trim().toLowerCase(Locale.ROOT); // normalise the parameter
        if (display == null || display.isBlank()) display = email.substring(0, email.indexOf('@'));
    }
}
```

Also new in 16: inner classes may declare static members (so a record can live inside an inner class),
and `Class.isRecord()` / `getRecordComponents()` are standard. As in the previews, record deserialization
always runs the canonical constructor (the demo shows a tampered stream being rejected).

**When to use:** DTOs, value objects, keys, multiple return values, local intermediate types in streams.
**Common mistakes:** array or mutable-list components (copy them; equals compares arrays by reference);
expecting JavaBeans `getX()` names (accessors are `x()`); trying to add instance fields or extend a class;
forgetting that a non-canonical constructor must call `this(...)`.

## Pattern matching for instanceof (JEP 394, standard)

```java
if (value instanceof String s && !s.isBlank()) return Integer.parseInt(s.strip());
if (!(v instanceof String s) || s.isEmpty()) continue;   // s in scope after this line
```

Changes from the previews: binding variables are **not** implicitly final any more, and
`expr instanceof T t` is a **compile error** when `expr`'s type is already a subtype of `T` (always true,
so a bug). Both are checked by compiling snippets in `CompilerAndJvmIntegrationTest`.
**When to use:** `equals`, conversion of loosely typed data, tree walking.
**Common mistakes:** using the binding to the right of `x instanceof String s ||` (not in scope there; it is
after the negated `!(x instanceof String s) ||`, as above); matching an `Object` against `List<String>`
(compile error, use `List<?>`).

## Sealed classes (JEP 397, preview 2)

```java
public sealed interface ParseResult permits Ok, Warning, Failure {}
public record Ok(int value) implements ParseResult {}          // records are implicitly final
Class<?>[] subs = ParseResult.class.getPermittedSubclasses();  // new in 16: Class<?>[]
```

Changes from 15: `getPermittedSubclasses()` returns `Class<?>[]` (was `permittedSubclasses()` returning
`ClassDesc[]`), contextual keywords specified, casts checked against sealed hierarchies.
**Common mistakes:** forgetting `final`/`sealed`/`non-sealed` on a permitted subclass; expecting an
exhaustive `switch` (Java 21).

## Stream.toList and mapMulti

```java
List<String> names = people.stream().map(Person::name).toList();   // unmodifiable, nulls allowed
List<String> units = orders.stream().<String>mapMulti((order, sink) -> {
    for (int i = 0; i < order.quantity(); i++) sink.accept(order.item());
}).toList();
```

**When to use:** `toList()` whenever the result is not modified; `mapMulti` when each element turns into
a few elements computed imperatively (or when flattening heterogeneous data), to avoid a `Stream` per element.
**Common mistakes:** replacing `collect(Collectors.toList())` with `toList()` and then calling `add`
(`UnsupportedOperationException`); assuming `toList()` rejects nulls like `toUnmodifiableList()` (it does not);
forgetting the type witness `<String>mapMulti` (inference often picks `Object`).

## Unix-domain socket channels (JEP 380)

```java
var address = UnixDomainSocketAddress.of(dir.resolve("svc.sock"));
try (var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
    server.bind(address);
    try (var client = SocketChannel.open(address); var conn = server.accept()) { ... }
}
```

**When to use:** fast, local-only IPC (sidecars, agents, local databases), protected by file permissions.
`ExtendedSocketOptions.SO_PEERCRED` tells you the peer's user/group.
**Common mistakes:** not deleting the socket file (the next `bind` fails); paths longer than ~100 bytes
(OS limit); trying `java.net.Socket` (only NIO channels support them). The tests skip themselves where the
platform has no support.

## Strong encapsulation by default (JEP 396)

`--illegal-access` now defaults to `deny`: `setAccessible(true)` on a private member of a JDK class throws
`InaccessibleObjectException`, and `trySetAccessible()` returns false. Fix: use a public API, or open the
package explicitly with `--add-opens java.base/java.lang=ALL-UNNAMED` (tested in a child JVM).
`sun.misc.Unsafe` (module `jdk.unsupported`) is still open. In 16 `--illegal-access=permit` still works
with a deprecation warning; Java 17 (JEP 403) removes it. `BehaviourRegressionTest` pins both behaviours.

## InvocationHandler.invokeDefault

```java
InvocationHandler h = (proxy, method, args) -> method.isDefault()
        ? InvocationHandler.invokeDefault(proxy, method, args)   // run the interface's default code
        : handleAbstract(method, args);
```

**Common mistakes:** calling it for an abstract method (`IllegalArgumentException`); forgetting that
`toString`/`equals`/`hashCode` also reach the handler.

## Day periods (`B`)

`DateTimeFormatter.ofPattern("h:mm B", Locale.US)` formats 15:30 as `3:30 in the afternoon`;
`DateTimeFormatterBuilder.appendDayPeriodText(TextStyle)` does the same in a builder. Always pass a
`Locale`; the words come from CLDR and can change between JDK versions around noon/midnight.

## Warnings for value-based classes (JEP 390)

The wrapper constructors (`new Integer(5)` etc.) are deprecated **for removal**; javac warns
(`[synchronization]`) when you `synchronized` on an `Integer`, `Optional`, `LocalDate`, ...; the JVM can
report it at run time with `-XX:+UnlockDiagnosticVMOptions -XX:DiagnoseSyncOnValueBasedClasses=2` (log)
or `=1` (fatal error). All three are tested. **Fix:** use `valueOf`/autoboxing, compare with `equals`,
and lock on a private `Object`.

## HttpClient additions

`HttpRequest.newBuilder(original, (name, value) -> !name.equalsIgnoreCase("Authorization"))` copies a
request (URI, method, body, headers you keep, timeout); `BodyPublishers.concat(a, b, c)` sends several
publishers as one body. Set a `timeout` on every request, because the default is to wait for ever.
Both are exercised against a local `HttpServer` on port 0.

## Smaller APIs

`Objects.checkIndex/checkFromToIndex/checkFromIndexSize` for `long`, `IndexOutOfBoundsException(long)`;
`Reference.refersTo(obj)` (test a weak reference without `get()`); absolute bulk
`ByteBuffer.put(int, ByteBuffer, int, int)` on every buffer type; `Lookup.defineHiddenClassWithClassData`
and `MethodHandles.classData`; `VarHandle.withInvokeExactBehavior`; `jdk.jfr.consumer.EventStream.onMetadata`;
`MGF1ParameterSpec.SHA3_*`.

## JVM / tooling changes

* **jpackage (JEP 392)** is standard: `jpackage --input target --main-jar app.jar --type app-image`
  builds a native package or app image with a bundled runtime; `ToolProvider.findFirst("jpackage")`
  runs it in-process (the test calls `--version`).
* **Vector API (JEP 338)**, **Foreign Linker (JEP 389)**, **Foreign-Memory Access (JEP 393)**:
  incubator modules `jdk.incubator.vector` / `jdk.incubator.foreign`. Using them needs
  `--add-modules` at compile and run time and their APIs changed in every later release, so this module
  only checks that they ship (they are not resolved by default).
* **ZGC concurrent thread-stack processing (JEP 376)**, **Elastic Metaspace (JEP 387)** – JVM internals.
* **Alpine/musl (JEP 386)** and **Windows/AArch64 (JEP 388)** ports – new platforms.
* **C++14 (JEP 347), Git (JEP 357), GitHub (JEP 369)** – OpenJDK development process only.

## How to run

Use the JDK named in `.java-version` (16). The sealed-classes preview needs exactly this version.

```bash
export JAVA_HOME=/path/to/jdk-16
make test               # unit + integration + regression
make test-unit
make test-integration
make test-regression
make golden             # rewrite tests/regression/golden/*.txt after an intended change
mvn -q compile && java --enable-preview -cp target/classes com.tutorials.java16.streams.StreamsExample
```

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/`. From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java16.records.RecordsExample   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make, with the JVM flags the test JVM gets from `pom.xml` (the Makefile's `JAVA_FLAGS`):

```bash
mvn -q compile && java --enable-preview -cp target/classes \
     com.tutorials.java16.records.RecordsExample
```

### Main class per feature

| Feature | Main class |
|---|---|
| Day periods: pattern letter `B`, `appendDayPeriodText` | `com.tutorials.java16.dayperiods.DayPeriodsExample` |
| Strongly encapsulate JDK internals by default | `com.tutorials.java16.encapsulation.EncapsulationExample` |
| `HttpRequest.newBuilder(request, filter)`, `BodyPublishers.concat` | `com.tutorials.java16.httpclient.HttpClientExample` |
| JVM / tooling changes (jpackage, Vector API and Foreign Linker incubators) | `com.tutorials.java16.jvmchanges.JvmChangesExample` |
| Pattern matching for `instanceof` | `com.tutorials.java16.patternmatching.PatternMatchingExample` |
| `InvocationHandler.invokeDefault` | `com.tutorials.java16.proxies.ProxiesExample` |
| Records | `com.tutorials.java16.records.RecordsExample` |
| Sealed classes | `com.tutorials.java16.sealedclasses.SealedClassesExample` |
| `Objects.checkIndex(long, long)`, `Reference.refersTo`, absolute bulk `put`, hidden-class data | `com.tutorials.java16.smallapis.SmallApisExample` |
| `Stream.toList()`, `mapMulti` (+ primitive variants) | `com.tutorials.java16.streams.StreamsExample` |
| Unix-domain socket channels, `SO_PEERCRED` | `com.tutorials.java16.unixsockets.UnixSocketsExample` |
| Warnings for value-based classes | `com.tutorials.java16.valuebased.ValueBasedExample` |

## Upgrading from Java 15

* Remove `--enable-preview` for records and pattern matching (still needed for sealed classes).
* Code or libraries that use deep reflection into the JDK now fail with `InaccessibleObjectException`;
  upgrade the library, or add targeted `--add-opens` (temporary relief: `--illegal-access=permit`, gone in 17).
* Replace `new Integer(...)`/`new Long(...)` etc. with `valueOf`; stop synchronizing on wrappers.
* `getPermittedSubclasses()` replaces the preview `permittedSubclasses()` from 15.
* Previously legal `if (s instanceof CharSequence cs)` on a `String` no longer compiles.

## Previews in this release

Sealed classes (JEP 397, 2nd preview) compile and run only with `--enable-preview` on JDK 16 exactly
(the pom passes it to `javac` and Surefire; `support.JavaProcess` passes it to child JVMs). They became
standard in Java 17.
