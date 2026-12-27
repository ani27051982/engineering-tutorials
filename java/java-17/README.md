# Java 17: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-17.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

**Released:** 14 September 2021 · **LTS:** yes (the long-term-support release after Java 11; the next LTS was Java 21)

Java 17 made **sealed classes** standard, added the **`RandomGenerator`** family of pseudo-random
generators, **`HexFormat`**, **`InstantSource`** and **context-specific deserialization filters**,
restored **always-strict floating point**, and finished **strong encapsulation** of the JDK internals
(`--illegal-access` is gone). It previewed **pattern matching for `switch`**, incubated the **Foreign
Function & Memory API** and the **Vector API**, deprecated the **Security Manager** and the **Applet API**
for removal, and removed **RMI Activation** and the experimental **AOT/JIT compiler**.

Every feature below has its own package under `src/main/java/com/tutorials/java17/`, a runnable `demo`,
unit tests, and a golden file that pins the demo output. Each source file explains the feature in its
comments, so the code and this page can be read side by side.

## Features

| Feature | JEP / API | Status | Package | Tests |
|---|---|---|---|---|
| Sealed classes | JEP 409 | Standard | `sealedclasses` | `SealedClassesExampleTest`, `CompilerIntegrationTest`, `TokenServiceIntegrationTest`, `BehaviourRegressionTest`, golden |
| Pattern matching for `switch` | JEP 406 | **Preview (1st)** | `patternswitch` | `PatternSwitchExampleTest`, `CompilerIntegrationTest`, `TokenServiceIntegrationTest`, `BehaviourRegressionTest`, golden |
| Enhanced pseudo-random number generators (`RandomGenerator`) | JEP 356 | Standard | `randomgenerator` | `RandomGeneratorExampleTest`, `TokenServiceIntegrationTest`, `BehaviourRegressionTest`, golden |
| `java.util.HexFormat` | API | Standard | `hexformat` | `HexFormatExampleTest`, `TokenServiceIntegrationTest`, `BehaviourRegressionTest`, golden |
| Context-specific deserialization filters | JEP 415 | Standard | `deserializationfilters` | `DeserializationFiltersExampleTest`, `JvmFlagsIntegrationTest`, `TokenServiceIntegrationTest`, `BehaviourRegressionTest`, golden |
| Strongly encapsulate JDK internals | JEP 403 | Standard (behaviour change) | `encapsulation` | `EncapsulationExampleTest`, `JvmFlagsIntegrationTest`, `BehaviourRegressionTest`, golden |
| Restore always-strict floating-point semantics | JEP 306 | Standard (language change) | `floatingpoint` | `StrictFloatingPointExampleTest`, `CompilerIntegrationTest`, golden |
| `java.time.InstantSource` | API | Standard | `instantsource` | `InstantSourceExampleTest`, `TokenServiceIntegrationTest`, golden |
| `Map.Entry.copyOf`, `Process.inputReader/errorReader`, `MethodHandles.tableSwitch` | API | Standard | `smallapis` | `SmallApisExampleTest`, `BehaviourRegressionTest`, golden |
| Deprecate the Security Manager for removal | JEP 411 | Deprecation | `jvmchanges` | `JvmChangesExampleTest`, `JvmFlagsIntegrationTest`, `BehaviourRegressionTest`, golden |
| Deprecate the Applet API for removal | JEP 398 | Deprecation | `jvmchanges` | `JvmChangesExampleTest`, golden |
| Remove RMI Activation | JEP 407 | Removal | `jvmchanges` | `JvmChangesExampleTest`, `BehaviourRegressionTest`, golden |
| Remove the experimental AOT and JIT compiler | JEP 410 | Removal | `jvmchanges` | `JvmChangesExampleTest`, `JvmFlagsIntegrationTest`, golden |
| Foreign Function & Memory API | JEP 412 | Incubator (1st) | `jvmchanges` (module check only) | `JvmChangesExampleTest` |
| Vector API | JEP 414 | Incubator (2nd) | `jvmchanges` (module check only) | `JvmChangesExampleTest` |
| New macOS rendering pipeline (Metal) | JEP 382 | JVM / desktop | JVM / tooling, no code | – |
| macOS/AArch64 port | JEP 391 | Port | JVM / tooling, no code | – |

## Sealed classes (JEP 409, standard)

**What:** a `sealed` class or interface names the only classes that may extend or implement it.
Each permitted subclass says how the hierarchy continues: `final`, `sealed` (closed again) or
`non-sealed` (open again). Records are implicitly final and make natural leaves.

```java
public sealed interface Shape permits Circle, Square, Rectangle {}
public record Circle(double radius) implements Shape {}
public record Square(double side) implements Shape {}
public record Rectangle(double width, double height) implements Shape {}

Class<?>[] subs = Shape.class.getPermittedSubclasses();   // [Circle, Square, Rectangle]
```

**Problem it solves:** before 17 you could not say "a Shape is a Circle OR a Square OR a Rectangle"
except by making the base type package-private or final. Now the set of subtypes is part of the API:
readers know every case, and the compiler can check that a pattern `switch` handles them all
(preview in 17, standard in 21). Previews: JEP 360 (15), JEP 397 (16).
**When to use:** closed domain models (results, events, commands, AST nodes, payment types).
**Common mistakes:** forgetting `final`/`sealed`/`non-sealed` on a permitted subclass
(`compiler.err.non.sealed.sealed.or.final.expected`); putting permitted subclasses in another package
of the unnamed module (they must be in the same module, and in the same package if there is no named
module); expecting `getPermittedSubclasses()` to return an empty array for a non-sealed class (it returns `null`).

## Pattern matching for switch (JEP 406, preview 1)

**What:** `switch` can test types: `case Integer i ->`, guarded patterns `case Integer i && i > 100 ->`,
`case null`, and exhaustiveness checks over sealed types.

```java
return switch (shape) {              // no default: Shape is sealed, all cases are listed
    case Circle c -> Math.PI * c.radius() * c.radius();
    case Square s -> s.side() * s.side();
    case Rectangle r -> r.width() * r.height();
};
```

**Problem it solves:** long `if (x instanceof A a) ... else if (x instanceof B b) ...` chains that the
compiler cannot check for completeness, and the `NullPointerException` of every old `switch` on null.
**When to use:** on JDK 17 only to learn and experiment: it is a preview. Its syntax changed: the
guard `&&` became `when` in Java 19, and the feature became standard in Java 21 (JEP 441).
**Common mistakes:** putting `case Integer i` before `case Integer i && i > 100` (the guarded case is
then dominated, a compile error); forgetting that a pattern switch without `case null` still throws
`NullPointerException`, except that in 17 and 18 a total pattern such as `case Object o` also receives
`null` (since 19 it does not); shipping preview code to production.

## Enhanced pseudo-random number generators (JEP 356)

**What:** one interface, `java.util.random.RandomGenerator`, for every generator: the legacy
`Random`, `SplittableRandom`, `SecureRandom` and `ThreadLocalRandom`, plus new LXM and Xoshiro/Xoroshiro
algorithms picked by name through `RandomGeneratorFactory`.

```java
RandomGenerator g = RandomGeneratorFactory.of("L64X128MixRandom").create(42);  // seeded, reproducible
int die = g.nextInt(1, 7);                                                     // [1, 7)
RandomGenerator.SplittableGenerator parent = (RandomGenerator.SplittableGenerator) g;
parent.splits(4).forEach(child -> ...);                                        // independent streams
```

**Problem it solves:** code was tied to one concrete class (`Random`), the old algorithms were weak
for parallel work, and there was no common way to ask for "a splittable/jumpable generator".
**When to use:** accept `RandomGenerator` in your APIs; use a named algorithm + seed for reproducible
simulations and tests; `SecureRandom` for anything security related (tokens, keys).
**Common mistakes:** using a non-cryptographic generator for secrets; relying on
`RandomGenerator.getDefault()` staying the same algorithm (it may change; name the algorithm if you need
reproducibility); `nextInt(5, 5)` throws (empty range).

## HexFormat

**What:** `java.util.HexFormat` formats and parses hexadecimal: byte arrays with optional delimiter,
prefix, suffix and upper case; single values with `toHexDigits`; parsing with `parseHex`/`fromHexDigits`.

```java
HexFormat.ofDelimiter(":").withUpperCase().formatHex(mac);   // "00:1A:2B:3C:4D:5E"
HexFormat.of().parseHex("cafe");                             // {(byte) 0xca, (byte) 0xfe}
HexFormat.of().toHexDigits(255);                             // "000000ff"
```

**Problem it solves:** everybody wrote their own `bytesToHex` or pulled in a library for it.
**When to use:** checksums, MAC addresses, tokens, debug dumps.
**Common mistakes:** forgetting that the prefix (e.g. `0x`) is applied to every byte; odd-length
input to `parseHex` throws `IllegalArgumentException`; `HexFormat` is immutable, so `withUpperCase()`
returns a new instance that must be used.

## Context-specific deserialization filters (JEP 415)

**What:** Java 9 added per-stream and JVM-wide `ObjectInputFilter`s. Java 17 adds a JVM-wide **filter
factory** (`Config.setSerialFilterFactory` or `-Djdk.serialFilterFactory=<class>`) that chooses the
filter for every stream, and static helpers `allowFilter`, `rejectFilter`, `merge` and
`rejectUndecidedClass` to build filters from predicates.

```java
ObjectInputFilter allow = ObjectInputFilter.allowFilter(MyApp::isTrusted, Status.REJECTED);
in.setObjectInputFilter(ObjectInputFilter.rejectUndecidedClass(ObjectInputFilter.merge(allow, limits)));
```

**Problem it solves:** deserializing untrusted bytes can instantiate any class on the class path
(gadget-chain attacks). One global filter could not fit every library in an application; the factory
lets each context get its own filter.
**When to use:** whenever you still read Java serialization from outside the process.
**Common mistakes:** setting the factory twice, or after the first `ObjectInputStream` was created (both
throw `IllegalStateException`); a factory that returns only the requested filter, so that code setting its
own stream filter switches the JVM-wide one off (merge both);
allow-listing a `HashMap` but not the `Map.Entry[]` it asks about while reading
(`TokenServiceIntegrationTest` shows this); expecting `String` to be checked as a class (it is written
without a class descriptor, so a class filter never sees it).

## Strong encapsulation of JDK internals (JEP 403)

**What:** the `--illegal-access` option is gone (ignored with a warning). Code on the class path can no
longer use deep reflection into JDK packages such as `java.lang` unless the package is opened with
`--add-opens`. Critical internal APIs such as `sun.misc.Unsafe` stay available through `jdk.unsupported`.

```java
Field value = String.class.getDeclaredField("value");
value.setAccessible(true);   // InaccessibleObjectException in 17, whatever --illegal-access says
```

**Problem it solves:** applications and libraries silently depending on JDK internals, which made
every upgrade risky and blocked security fixes.
**When to use / how to cope:** upgrade libraries; where you must, add targeted
`--add-opens java.base/java.lang=ALL-UNNAMED` and plan to remove it.
**Common mistakes:** passing `--illegal-access=permit` and believing it still does something.

## Always-strict floating point (JEP 306)

**What:** all floating-point arithmetic is strict IEEE 754 again, as it was before Java 1.2. The
`strictfp` modifier is now redundant, and `javac` 17 warns about it by default (lint category `strictfp`).

```java
double x = Double.MAX_VALUE * 2 / 2;   // Infinity, on every JVM and CPU, with or without strictfp
```

**Problem it solves:** x87-era "default" semantics could give different results on different hardware;
modern CPUs (SSE2) make strict arithmetic free, so the split only caused confusion.
**When to use:** nothing to do; remove `strictfp` when convenient.
**Common mistakes:** thinking "strict" means decimal: `0.1 + 0.2` is still `0.30000000000000004`.

## InstantSource

**What:** `java.time.InstantSource` is the "just tell me the current instant" part of `Clock`, without
a time zone. `Clock` now implements it; static factories `system()`, `fixed()`, `offset()`, `tick()`.

```java
final class Session {
    Session(InstantSource time, Duration ttl) { ... }          // inject time instead of calling Instant.now()
}
new Session(InstantSource.fixed(Instant.parse("2021-09-14T10:00:00Z")), Duration.ofMinutes(30));
```

**Problem it solves:** code that only needs instants had to take a whole `Clock` (with a zone) or call
`Instant.now()` directly, which makes it hard to test.
**When to use:** any class that measures expiry, timeouts or timestamps; tests pass a fixed or manual source.
**Common mistakes:** calling `Instant.now()` deep inside the class anyway; forgetting `withZone` when a
`Clock` is needed for `LocalDateTime.now(clock)`.

## Smaller APIs

* `Map.Entry.copyOf(entry)`: an unmodifiable snapshot of an entry (live `HashMap` entries change with the map).
* `Process.inputReader()`, `errorReader()`, `outputWriter()`: `BufferedReader`/`Writer` for a child process
  without the `InputStreamReader` boilerplate (charset defaults to `native.encoding`). Read or discard BOTH
  output streams: a child blocks once an unread pipe is full (64 KB on Linux).
* `MethodHandles.tableSwitch(default, cases...)`: a method handle that dispatches on an int index (a
  building block for language runtimes).

## JVM / tooling changes

* **Security Manager deprecated for removal (JEP 411)**: `SecurityManager`, `System.getSecurityManager`
  and friends are `@Deprecated(forRemoval = true, since = "17")`; enabling it on the command line prints a
  warning (`JvmFlagsIntegrationTest`). It was permanently disabled in Java 24.
* **Applet API deprecated for removal (JEP 398)**: `java.applet.*` (browsers dropped plugins long ago).
* **RMI Activation removed (JEP 407)**: package `java.rmi.activation` and the `rmid` tool are gone;
  the rest of RMI stays.
* **Experimental AOT and JIT compiler removed (JEP 410)**: `jaotc`, the `jdk.aot` module and
  `-XX:+UseAOT` are gone (the flag is now "Unrecognized VM option").
* **Foreign Function & Memory API (JEP 412, incubator)** and **Vector API (JEP 414, 2nd incubator)**:
  modules `jdk.incubator.foreign` and `jdk.incubator.vector`. They need `--add-modules` at compile and
  run time and their APIs changed in every later release (FFM became standard in 22), so this module
  only checks that they ship.
* **New macOS rendering pipeline (JEP 382)** and **macOS/AArch64 port (JEP 391)**: JVM / tooling, no code.

## How to run

Use the JDK named in `.java-version` (17). The pattern-switch preview needs exactly this version.

```bash
export JAVA_HOME=/path/to/jdk-17
make test               # unit + integration + regression
make test-unit
make test-integration
make test-regression
make golden             # rewrite tests/regression/golden/*.txt after an intended change
mvn -q compile && java --enable-preview -cp target/classes com.tutorials.java17.randomgenerator.RandomGeneratorExample
```

The sample in `samples/sealed-shapes/` is compiled and run by `CompilerIntegrationTest`; by hand:

```bash
javac --release 17 --enable-preview -d /tmp/shapes samples/sealed-shapes/ShapesApp.java
java --enable-preview -cp /tmp/shapes ShapesApp
```

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/` (the child-JVM entry points marked
in the table print what the integration tests check instead). From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java17.sealedclasses.SealedClassesExample   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make, with the JVM flags the test JVM gets from `pom.xml` (the Makefile's `JAVA_FLAGS`):

```bash
mvn -q compile && java --enable-preview -cp target/classes \
     com.tutorials.java17.sealedclasses.SealedClassesExample
```

`FilterFactoryMain` is the child JVM of the deserialization-filter example. It shows the JVM-wide
filter factory only when one is configured, so `make run` and `make run-all` start it with the
same system property as `JvmFlagsIntegrationTest`:

```bash
java --enable-preview -Djdk.serialFilterFactory=com.tutorials.java17.deserializationfilters.RejectDateFilterFactory \
     -cp target/classes com.tutorials.java17.deserializationfilters.FilterFactoryMain
```

(Pass `api` as its argument instead to install the factory in code.)

### Main class per feature

| Feature | Main class |
|---|---|
| Context-specific deserialization filters | `com.tutorials.java17.deserializationfilters.DeserializationFiltersExample` |
| Context-specific deserialization filters: JVM-wide filter factory (child-JVM entry point) | `com.tutorials.java17.deserializationfilters.FilterFactoryMain` |
| Strongly encapsulate JDK internals | `com.tutorials.java17.encapsulation.EncapsulationExample` |
| Restore always-strict floating-point semantics | `com.tutorials.java17.floatingpoint.StrictFloatingPointExample` |
| `java.util.HexFormat` | `com.tutorials.java17.hexformat.HexFormatExample` |
| `java.time.InstantSource` | `com.tutorials.java17.instantsource.InstantSourceExample` |
| JVM / tooling changes (Security Manager and Applet deprecations, removals, incubators) | `com.tutorials.java17.jvmchanges.JvmChangesExample` |
| Pattern matching for `switch` | `com.tutorials.java17.patternswitch.PatternSwitchExample` |
| Enhanced pseudo-random number generators (`RandomGenerator`) | `com.tutorials.java17.randomgenerator.RandomGeneratorExample` |
| Sealed classes | `com.tutorials.java17.sealedclasses.SealedClassesExample` |
| `Map.Entry.copyOf`, `Process.inputReader/errorReader`, `MethodHandles.tableSwitch` | `com.tutorials.java17.smallapis.SmallApisExample` |

## Upgrading from Java 16

* Remove `--enable-preview` for sealed classes (standard now); keep it only for pattern-matching `switch`.
* `--illegal-access` no longer exists: deep reflection into the JDK fails unless you `--add-opens` the
  package. Upgrade libraries that relied on it (old versions of mocking, serialization and bytecode tools).
* Code using the Security Manager still works but warns; plan its replacement.
* `java.rmi.activation` and the `jaotc`/`-XX:+UseAOT` options are gone.
* `strictfp` is redundant; `javac` reports it (silence with `-Xlint:-strictfp` or remove the modifier).
* As an LTS, 17 is the usual upgrade target from 11: also read the Java 12–16 folders (switch
  expressions, text blocks, records, `instanceof` patterns, `Stream.toList`, helpful NPE messages).

## Previews in this release

Pattern matching for `switch` (JEP 406, 1st preview) compiles and runs only with `--enable-preview` on
JDK 17 exactly. The pom passes the flag to `javac` and Surefire, and `support.JavaProcess` passes it to
child JVMs. The `&&` guard syntax used here was replaced by `when` in Java 19; the feature became
standard in Java 21 (JEP 441).
