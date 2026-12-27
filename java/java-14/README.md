# Java 14: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-14.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

> **Released:** 17 March 2020 · **LTS:** no (six-month feature release, superseded by Java 15)
> · **JDK for this folder:** exactly 14 (see `.java-version`; the preview code needs it)

Java 14 is a big release for the language. **Switch expressions** become standard after two
previews, and three new previews arrive: **records** (JEP 359), **pattern matching for
`instanceof`** (JEP 305) and a second round of **text blocks** (JEP 368). On the JVM side,
**helpful NullPointerException messages** finally say which reference was null, **JFR event
streaming** lets a program watch Flight Recorder events live, and two old pieces are removed: the
CMS garbage collector and Pack200. `jpackage` and the foreign-memory access API appear as
incubators.

Every feature with code has a package under `src/main/java/com/tutorials/java14` with a runnable
`demo`, unit tests in `tests/unit` and a golden output in `tests/regression/golden`.

## Features

| Feature | JEP / API | Status | Package | Tests |
|---|---|---|---|---|
| Switch expressions | JEP 361 | **Standard** (after previews in 12 and 13) | `switchexpressions` | `SwitchExpressionsExampleTest`, `TicketSalesIntegrationTest`, `LedgerPreviewIntegrationTest`, `BehaviourRegressionTest` |
| Helpful NullPointerExceptions | JEP 358 | JVM feature (flag, off by default in 14) | `helpfulnpe` + `jvm` | `HelpfulNullPointerExampleTest`, `JvmFeaturesIntegrationTest`, `BehaviourRegressionTest` |
| Records | JEP 359 | **Preview** (1st preview) | `records` | `RecordsExampleTest`, `LedgerPreviewIntegrationTest`, `PreviewGoldenOutputTest`, `PreviewBehaviourRegressionTest` |
| Pattern matching for `instanceof` | JEP 305 | **Preview** (1st preview) | `patternmatching` | `InstanceofPatternExampleTest`, `LedgerPreviewIntegrationTest`, `PreviewGoldenOutputTest`, `PreviewBehaviourRegressionTest` |
| Text blocks (`\<newline>`, `\s`) | JEP 368 | **Preview** (2nd preview) | `textblocks` | `TextBlocksSecondPreviewExampleTest`, `LedgerPreviewIntegrationTest`, `PreviewGoldenOutputTest`, `PreviewBehaviourRegressionTest` |
| JFR event streaming (`RecordingStream`) | JEP 349 | Standard (new API) | `jfrstreaming` | `EventStreamingExampleTest`, `TicketSalesIntegrationTest`, `BehaviourRegressionTest` |
| `@java.io.Serial` | API | Standard | `serial` | `SerialAnnotationExampleTest`, `LedgerPreviewIntegrationTest` |
| `PrintStream.writeBytes(byte[])`, `write(byte[])` override | API | Standard | `iostreams` | `PrintStreamWriteBytesExampleTest`, `BehaviourRegressionTest` |
| Accounting currency format (`-u-cf-account`) | Locale data / API behaviour | Standard | `currency` | `AccountingCurrencyExampleTest`, `TicketSalesIntegrationTest`, `BehaviourRegressionTest` |
| Remove the CMS garbage collector | JEP 363 | Removal | `removals` | `RemovalsExampleTest`, `JvmFeaturesIntegrationTest` |
| Remove Pack200 tools and API | JEP 367 | Removal | `removals` | `RemovalsExampleTest`, `BehaviourRegressionTest` |
| NUMA-aware memory allocation for G1 | JEP 345 | JVM / tooling | `jvm` | `JvmFeaturesExampleTest`, `JvmFeaturesIntegrationTest` |
| ZGC on macOS and Windows | JEP 364, 365 | JVM / tooling (experimental) | `jvm` | `JvmFeaturesIntegrationTest` (Linux run) |
| Packaging tool `jpackage` | JEP 343 | **Incubator** (`jdk.incubator.jpackage`) | – | JVM / tooling, documented below |
| Foreign-memory access API | JEP 370 | **Incubator** (`jdk.incubator.foreign`) | – | documented below, no code |
| Non-volatile mapped byte buffers | JEP 352 | Standard (JDK-specific API) | – | documented below, no code (needs NVM hardware) |
| Deprecate ParallelScavenge + SerialOld combination | JEP 366 | Deprecation | – | documented below |
| Deprecate the Solaris and SPARC ports | JEP 362 | Deprecation | – | documented below |

## Switch expressions (JEP 361, standard)

**What it is.** The switch expressions previewed in Java 12 and 13 are final, exactly in their
Java 13 form: arrow labels without fall-through, several labels per case, `switch` as an expression
that must be exhaustive, and `yield` to hand a value out of a block or a colon group.

**The problem it solves.** Forgotten `break`s, and the "declare a variable, assign it in every
case" dance needed to compute a value.

```java
int price = switch (ticket) {      // no default: every enum constant is covered
    case SECOND -> 1_200;
    case FIRST -> 2_900;
    case SLEEPER -> 4_500;
    case STAFF -> 0;
};

int fare = switch (ticket) {
    case STAFF -> 0;
    case SECOND, FIRST, SLEEPER -> {
        if (km < 0) throw new IllegalArgumentException("distance must be >= 0");
        yield priceInCents(ticket) + perKm * km;
    }
};
```

**When to use it.** Any switch that computes a value; arrow labels for any switch where
fall-through would be a bug.

**Common mistakes.**
- A switch expression over `int` or `String` without `default`: compile error (not exhaustive).
- Mixing `->` and `:` labels in one switch: compile error.
- Calling your own method named `yield` without a qualifier: write `this.yield(x)`.
- Expecting `case null` or type patterns in `case`: those came with Java 21. A `null` selector still
  throws `NullPointerException`.

## Helpful NullPointerExceptions (JEP 358)

**What it is.** The JVM analyses the failing bytecode and explains the NPE:
`Cannot read field "name" because "order.customer" is null`. Calls, field reads and writes, array
loads and stores, unboxing and `throw null` all get a message naming the null expression.

**The problem it solves.** In `a.b.c.d = 1` a plain NPE plus a line number does not tell you
which of `a`, `a.b`, `a.b.c` was null.

```bash
java -XX:+ShowCodeDetailsInExceptionMessages -cp target/classes \
     com.tutorials.java14.helpfulnpe.HelpfulNullPointerExample
```

**When to use it.** Always, in development and production; in Java 14 you must switch it on (this
module's surefire `argLine` does), from Java 15 it is on by default.

**Common mistakes.**
- Forgetting that the flag is **off by default in 14**: the message is then `null`
  (`JvmFeaturesIntegrationTest` runs the demo with the flag on and off).
- Expecting local variable names without debug info: classes compiled without `-g` show
  `"<local1>"` instead (Maven compiles with `-g` by default).
- Parsing the message in code: it is meant for humans and may change between releases. NPEs that
  code creates itself (`Objects.requireNonNull(x, "id")`) keep their own message.

## Records (JEP 359, PREVIEW)

**What it is.** `record Point(int x, int y) {}` declares a final class with private final fields, a
public canonical constructor, accessors `x()` and `y()`, and value-based `equals`, `hashCode` and
`toString` (`Point[x=1, y=2]`).

**The problem it solves.** Data carriers (DTOs, keys, tuples, events) that need dozens of lines of
boilerplate and are easy to get wrong (an `equals` that forgets a field).

```java
public record Range(int lo, int hi) {
    public Range {                                  // compact canonical constructor
        if (lo > hi) throw new IllegalArgumentException("(" + lo + "," + hi + ")");
    }                                               // fields assigned automatically afterwards
}

public record Basket(String owner, List<String> items) {
    public Basket { items = List.copyOf(items); }   // reassign the parameter: defensive copy
}
```

**When to use it.** Immutable data whose identity is its values. Local records (declared inside a
method) make good named tuples for intermediate results. `Class.isRecord()` and
`getRecordComponents()` (preview APIs in 14) let frameworks discover the components.

**Common mistakes.**
- Trying to add instance fields or `extends`: not allowed (static fields and methods are fine,
  interfaces are fine).
- Storing a mutable list as is: the record is only shallowly immutable, copy in the constructor.
- **Java 14 rule:** an explicitly declared canonical constructor (also the compact form) must be
  `public`. Java 15 relaxed this; `PreviewBehaviourRegressionTest` pins the Java 14 rule.
- Naming accessors `getX()`: the accessor is `x()`.

## Pattern matching for `instanceof` (JEP 305, PREVIEW)

**What it is.** `obj instanceof String s` tests the type and binds `s`, already cast, where the
test is known to have succeeded.

**The problem it solves.** The test-declare-cast triple (`if (o instanceof String) { String s =
(String) o; ... }`) repeats the type and invites copy-paste mistakes.

```java
if (value instanceof Integer i) return i + 1;
return other instanceof Money m && m.cents == cents && m.currency.equals(currency);   // equals()
if (!(value instanceof Integer number)) return -1;
return number * 2;                                  // in scope: the method returned otherwise
```

**When to use it.** `equals` methods, visitors over unrelated types, parsing heterogeneous data.

**Common mistakes.** Using the binding on the right of `x instanceof String s ||` (not in scope, compile
error; after the negated `!(x instanceof String s) ||` it is); trying to assign to it (implicitly
final in 14 and 15, allowed from 16); forgetting that `null` never matches.

## Text blocks, second preview (JEP 368, PREVIEW)

**What it is.** Text blocks as in Java 13, plus two escapes: `\<line-terminator>` joins a line with
the next (wrap long lines in source without newlines in the value) and `\s` is one space that also
protects the spaces before it from trailing-space stripping.

```java
String sentence = """
    Text blocks in Java 14 can wrap a long line \
    without adding a newline to the value.""";

String table = """
    red    \s
    green  \s
    """;                 // every line exactly 8 characters wide
```

**When to use it.** Long messages and SQL in source; fixed-width text. **Common mistakes.** Using
`\s` or `\<newline>` on Java 13 (they do not exist there); `String.formatted` is still deprecated for
removal in 14 (permanent in 15).

## JFR event streaming (JEP 349)

**What it is.** `jdk.jfr.consumer.RecordingStream` (and `EventStream` for files and other
processes) delivers Flight Recorder events to callbacks while the recording runs, about once a
second.

```java
try (RecordingStream stream = new RecordingStream()) {
    stream.enable(OrderPlaced.class);                            // your own jdk.jfr.Event subclass
    stream.onEvent("com.tutorials.java14.OrderPlaced",
            e -> seen.add(e.getString("sku") + "=" + e.getLong("amountCents")));
    stream.startAsync();
    new OrderPlaced(...).commit();                               // producer side
}
```

**When to use it.** Low-overhead live monitoring (GC, CPU, locks, your own business events)
without polling MBeans or dumping files.

**Common mistakes.** Expecting events instantly (they arrive at the next flush, so tests wait on a
marker event rather than sleeping); doing slow work inside callbacks (they run on the stream's
single thread); forgetting to enable the event type.

## `@Serial`, `PrintStream.writeBytes`, accounting currency format

- **`@java.io.Serial`** marks `serialVersionUID`, `writeObject`, `readObject`, `writeReplace`,
  `readResolve` and friends as part of the serialization mechanism. It has source retention (no
  run-time effect); it documents intent and lets compilers check the declarations (later javac
  versions warn on misuse under `-Xlint:serial`). Common mistake: thinking it makes a typo'd method
  work. It does not; serialization still finds members only by exact name and signature.
- **`PrintStream.writeBytes(byte[])`** writes raw bytes with no checked exception (errors go to
  `checkError()`, like every other `PrintStream` method). `write(byte[])` is now overridden in
  `PrintStream` but still declares `IOException` for compatibility.
- **Accounting currency format:** `NumberFormat.getCurrencyInstance(Locale.forLanguageTag(
  "en-US-u-cf-account"))` formats -3.50 as `($3.50)`. Without the `cf` extension nothing changes.
  Common mistake: building the parentheses by hand, or expecting `Locale.US` alone to do it.

## Removals (JEP 363, JEP 367)

- **CMS** is gone. In Java 14 `-XX:+UseConcMarkSweepGC` is ignored with the warning
  `Ignoring option UseConcMarkSweepGC; support was removed in 14.0` and the JVM uses the default
  collector (G1). Later releases expire the flag (JDK 15 and later refuse to start with it). Move to G1
  (or ZGC/Shenandoah for low pauses).
- **Pack200** is gone: `java.util.jar.Pack200`, the `jdk.pack` module and the `pack200` /
  `unpack200` tools. `RemovalsExample` checks all three at run time.

## JVM / tooling

- **NUMA-aware G1 (JEP 345):** `-XX:+UseNUMA` now also works with G1, allocating young objects in
  memory local to the CPU that uses them. Accepted (and a no-op) on single-node machines; the
  integration test starts a JVM with it.
- **ZGC on macOS and Windows (JEP 364, 365):** the experimental ZGC
  (`-XX:+UnlockExperimentalVMOptions -XX:+UseZGC`) is no longer Linux-only.
- **`jpackage` (JEP 343, incubator, no code):** builds native installers (`.msi`, `.pkg`, `.deb`,
  `.rpm`) from a jar or a jlink image, e.g.
  `jpackage --name app --input target --main-jar app.jar`. In 14 it lives in the incubator module
  `jdk.incubator.jpackage` and prints an incubator warning; it became standard in Java 16. Not
  exercised here: it needs platform packaging tools and produces large artefacts.
- **Foreign-memory access API (JEP 370, incubator, no code):** `MemorySegment`, `MemoryAddress` and
  `MemoryLayout` in `jdk.incubator.foreign` (needs `--add-modules jdk.incubator.foreign`) give safe,
  deterministic access to memory outside the heap. The API changed incompatibly in every later
  incubator and became the standard FFM API in Java 22 (`java.lang.foreign`), so this folder only
  documents it rather than shipping code that teaches a dead API.
- **Non-volatile mapped byte buffers (JEP 352, no code):** `FileChannel.map` accepts the
  JDK-specific modes `ExtendedMapMode.READ_ONLY_SYNC` / `READ_WRITE_SYNC` (package
  `jdk.nio.mapmode`) for files on non-volatile memory (NVM); it needs a DAX file system and NVM
  hardware, so there is no reliable runnable check.
- **Deprecations:** the ParallelScavenge + SerialOld combination
  (`-XX:+UseParallelGC -XX:-UseParallelOldGC`, JEP 366) and the Solaris/SPARC ports (JEP 362).

## How to run

```bash
export JAVA_HOME=/path/to/jdk-14     # exactly 14: the preview code needs it
make test                            # unit + integration + regression
make test-unit
make test-integration
make test-regression
make golden                          # rewrite tests/regression/golden/*.txt

mvn -q compile
java -cp target/classes com.tutorials.java14.switchexpressions.SwitchExpressionsExample
java -XX:+ShowCodeDetailsInExceptionMessages -cp target/classes com.tutorials.java14.helpfulnpe.HelpfulNullPointerExample
java --enable-preview -cp target/classes com.tutorials.java14.records.RecordsExample
java --enable-preview -cp target/classes com.tutorials.java14.patternmatching.InstanceofPatternExample
java --enable-preview -cp target/classes com.tutorials.java14.textblocks.TextBlocksSecondPreviewExample
```

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/`. From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java14.switchexpressions.SwitchExpressionsExample   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make, with the JVM flags the test JVM gets from `pom.xml` (the Makefile's `JAVA_FLAGS`):

```bash
mvn -q compile && java --enable-preview -XX:+ShowCodeDetailsInExceptionMessages -cp target/classes \
     com.tutorials.java14.switchexpressions.SwitchExpressionsExample
```

### Main class per feature

| Feature | Main class |
|---|---|
| Accounting currency format (`-u-cf-account`) | `com.tutorials.java14.currency.AccountingCurrencyExample` |
| Helpful NullPointerExceptions | `com.tutorials.java14.helpfulnpe.HelpfulNullPointerExample` |
| `PrintStream.writeBytes(byte[])`, `write(byte[])` override | `com.tutorials.java14.iostreams.PrintStreamWriteBytesExample` |
| JFR event streaming (`RecordingStream`) | `com.tutorials.java14.jfrstreaming.EventStreamingExample` |
| JVM / tooling (helpful NPEs, NUMA-aware G1, ZGC on macOS and Windows) | `com.tutorials.java14.jvm.JvmFeaturesExample` |
| Pattern matching for `instanceof` | `com.tutorials.java14.patternmatching.InstanceofPatternExample` |
| Records | `com.tutorials.java14.records.RecordsExample` |
| Remove the CMS garbage collector; Remove Pack200 tools and API | `com.tutorials.java14.removals.RemovalsExample` |
| `@java.io.Serial` | `com.tutorials.java14.serial.SerialAnnotationExample` |
| Switch expressions | `com.tutorials.java14.switchexpressions.SwitchExpressionsExample` |
| Text blocks (`\<newline>`, `\s`) | `com.tutorials.java14.textblocks.TextBlocksSecondPreviewExample` |

## Upgrading from Java 13

- **CMS removed:** scripts with `-XX:+UseConcMarkSweepGC` still start, but on G1; review GC tuning
  flags that only CMS understood (`CMSInitiatingOccupancyFraction` and friends are ignored too).
- **Pack200 removed:** builds or update tools that call `Pack200` or the `pack200` tool break.
- **`java.security.acl` removed** (deprecated for removal since Java 9): use `java.security.Policy`
  and friends.
- **Deprecated for removal:** `Thread.suspend()` and `Thread.resume()` now carry
  `forRemoval = true`.
- **Switch expressions are standard:** code written for Java 13's preview compiles unchanged
  without `--enable-preview`. Text block code from 13 still needs the flag (second preview).
- **Preview class files are tied to their release:** anything compiled with Java 13's
  `--enable-preview` must be recompiled.
- **Helpful NPE messages** are opt-in in 14; if logs or tests compare NPE messages, expect them to
  change once you turn the flag on (and in Java 15, where it is the default).

## Previews in this release

- **Records, JEP 359, 1st preview** (2nd preview in 15 with JEP 384, standard in 16 with JEP 395).
- **Pattern matching for `instanceof`, JEP 305, 1st preview** (2nd preview in 15, standard in 16).
- **Text blocks, JEP 368, 2nd preview** (standard in 15).

They are compiled with `--enable-preview` and `--release 14` (see `pom.xml`) and run with
`--enable-preview` (surefire `argLine`, and the child JVMs the integration tests start). Preview
class files only run on the exact JDK that compiled them, so this folder must be built with JDK 14.
The preview code lives in its own packages (`records`, `patternmatching`, `textblocks`) and its own
test classes (`*Preview*`, `RecordsExampleTest`, `InstanceofPatternExampleTest`,
`TextBlocksSecondPreviewExampleTest`).
