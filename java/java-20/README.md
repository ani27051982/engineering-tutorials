# Java 20: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-20.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

Released **21 March 2023** (JSR 395). Java 20 is a **non-LTS** feature release: six months of
updates, then Java 21 (the next LTS) replaced it. The LTS before it is Java 17.

Java 20 has no new final language feature. It is the "last rehearsal" before Java 21: every
Project Amber and Loom feature that Java 21 finalized is here as a preview or incubator
(record patterns, pattern matching for `switch`, virtual threads, structured concurrency),
scoped values appear for the first time, and the FFM API gets its arena-based shape. The
standard (final) changes are small API additions and a few behaviour fixes that existing code
can notice.

| Feature | JEP / API | Status | Package (`com.tutorials.java20.`) | Tests |
|---|---|---|---|---|
| Scoped values | JEP 429, `jdk.incubator.concurrent.ScopedValue` | **Incubator** (1st) | `incubator.scopedvalues` | `unit.preview.ScopedValuesTest`, `integration.preview.ScopedRequestContextIntegrationTest`, `regression.preview.*` |
| Structured concurrency | JEP 437, `jdk.incubator.concurrent.StructuredTaskScope` | **Incubator** (2nd) | `incubator.structuredconcurrency` | `unit.preview.StructuredConcurrencyTest`, `integration.preview.ScopedRequestContextIntegrationTest`, `regression.preview.*` |
| Record patterns | JEP 432 (incl. enhanced `for`) | **Preview** (2nd) | `preview.recordpatterns` | `unit.preview.RecordPatternsTest`, `regression.preview.*` |
| Pattern matching for `switch` | JEP 433 | **Preview** (4th) | `preview.patternswitch` | `unit.preview.JsonRendererTest`, `integration.preview.ScopedRequestContextIntegrationTest`, `regression.preview.*` |
| Virtual threads | JEP 436 | **Preview** (2nd) | `preview.virtualthreads` | `unit.preview.VirtualThreadsTest`, `integration.preview.ScopedRequestContextIntegrationTest`, `regression.preview.PreviewGoldenOutputTest` |
| Foreign Function & Memory API | JEP 434, `Arena`, `SegmentScope` | **Preview** (2nd) | `preview.foreign` | `unit.preview.ForeignMemoryTest`, `regression.preview.*` |
| Named groups on `MatchResult` | `MatchResult.group/start/end(String)`, `namedGroups()`, `hasMatch()`; `Matcher`/`Pattern.namedGroups()` | Standard (API) | `regexnamedgroups` | `NamedGroupsTest`, `AccessLogReportIntegrationTest`, `BehaviourRegressionTest` |
| Access flags and class-file versions | `java.lang.reflect.AccessFlag`, `ClassFileFormatVersion`, `Class/Member.accessFlags()` | Standard (API) | `accessflags` + `samples/class-inspection` | `AccessFlagsTest`, `ClassFileInspectionIntegrationTest`, `BehaviourRegressionTest` |
| Half-precision floats | `Float.floatToFloat16`, `Float.float16ToFloat` | Standard (API) | `halfprecision` | `HalfPrecisionTest`, `AccessLogReportIntegrationTest`, `BehaviourRegressionTest` |
| URL constructors deprecated | `URL.of(URI, URLStreamHandler)`, `URI.toURL()` | Standard (API, deprecation) | `urlfactory` | `UrlFactoryTest`, `AccessLogReportIntegrationTest`, `BehaviourRegressionTest` |
| Unicode 15.0 | Kawi, Nag Mundari, CJK Extension H | Standard | `unicode15` | `Unicode15Test`, `BehaviourRegressionTest` |
| Behaviour changes | `IdentityHashMap.remove/replace` by identity, `Thread.stop()` throws | Standard (behaviour) | `changedbehaviour` | `ChangedBehaviourTest`, `BehaviourRegressionTest` |
| `javac -Xlint:lossy-conversions` | new lint category | JVM / tooling | `lossyconversions` + `samples/lossy-conversions` | `LossyConversionsTest`, `LossyConversionsLintIntegrationTest` |
| Vector API | JEP 438 | Incubator (5th), `jdk.incubator.vector` | none (see below) | none |

Every package has one class with small static methods, a `demo(PrintStream)` that prints a
deterministic walkthrough (compared with `tests/regression/golden/<name>.txt`) and a `main`.
Preview and incubator lines start with a status tag such as `[PREVIEW in Java 20, JEP 433 (4th preview)]`.

## Scoped values (JEP 429, INCUBATOR)

**What it is.** A `ScopedValue<T>` is a key that is bound to a value for the duration of one
call, readable anywhere below it in the call stack, and immutable while bound.

```java
static final ScopedValue<String> USER = ScopedValue.newInstance();

String reply = ScopedValue.where(USER, "alice", () -> handleRequest());   // Callable
ScopedValue.where(USER, "alice").where(REQUEST_ID, "r-42").run(() -> work());
// anywhere inside: USER.get(), USER.isBound(), USER.orElse("anonymous")
```

**The problem it solves.** `ThreadLocal` is mutable by anyone at any time, leaks when a pooled
thread forgets `remove()`, and inheriting it copies a map into every child thread (expensive
with millions of virtual threads). A scoped value cannot be changed, disappears when the call
returns, and is shared cheaply with structured subtasks.

**When to use it.** Passing context (user, transaction, tenant, trace id) through framework
code you do not control, especially with virtual threads.

**Common mistakes.** Calling `get()` outside a binding (`NoSuchElementException`; use
`isBound()` / `orElse`). Expecting a plain `new Thread` to see the binding (only
`StructuredTaskScope` subtasks inherit it). Forgetting `--add-modules jdk.incubator.concurrent`.
In Java 21 it moved to `java.lang.ScopedValue` (preview), so the import changes.

## Structured concurrency (JEP 437, INCUBATOR)

**What it is.** `StructuredTaskScope` runs a group of subtasks as one unit: fork them inside a
try-with-resources block, `join()` them, and the block cannot finish while a subtask still
runs. `ShutdownOnFailure` cancels the siblings on the first error, `ShutdownOnSuccess` keeps the
first result. New in this second incubator: subtasks **inherit scoped values**.

```java
try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
    Future<String> product = scope.fork(() -> fetchProduct(id));
    Future<Integer> price = scope.fork(() -> fetchPrice(id));
    scope.join();                                    // or joinUntil(deadline)
    scope.throwIfFailed(e -> new IllegalStateException("quote failed: " + e.getMessage()));
    return new Quote(product.resultNow(), price.resultNow());
}
```

**The problem it solves.** With a bare `ExecutorService`, a failed subtask leaves its siblings
running, cancellation is not propagated and thread dumps do not show who started what.

**Common mistakes.** Reading results before `join()`; letting a subtask escape the block; using
it without `--enable-preview` (subtasks are virtual threads). In Java 21 it moved to
`java.util.concurrent` (preview) and `fork` returns a `Subtask` instead of a `Future`.

## Record patterns (JEP 432, PREVIEW)

**What it is.** `Point(var x, var y)` tests the type and destructures the record in one step;
patterns nest. New in this second preview: **type-argument inference** (`Box(var s)` on a
`Box<String>`), **record patterns in enhanced `for`**, and named record patterns were removed.

```java
if (o instanceof Line(Point(var x1, var y1), Point(var x2, var y2))) {
    return Math.abs(x2 - x1) + Math.abs(y2 - y1);
}
if (box instanceof Box(Pair(var name, var age))) { ... }   // Box<Pair<String,Integer>> inferred
for (Point(var x, var y) : points) { sum += x * y; }        // Java 20 only
```

**The problem it solves.** Chains of `instanceof` + accessor calls to reach nested data.

**Common mistakes.** A record-pattern `for` loop throws `MatchException` on a `null` element
instead of skipping it. The enhanced-`for` form was **removed in Java 21**, so it lives in its
own class (`RecordPatternsInLoops`) here. A record pattern never matches `null` itself, but a
`var` component matches a `null` component.

## Pattern matching for switch (JEP 433, PREVIEW)

**What it is.** The fourth preview of type patterns, record patterns, `when` guards and
`case null` in `switch`, with exhaustiveness checking over sealed hierarchies.

```java
return switch (json) {               // Json is sealed: no default needed
    case JNull n -> "null";
    case JBool(var b) -> Boolean.toString(b);
    case JNumber(var d) when d == Math.rint(d) && d >= -0x1p63 && d < 0x1p63 -> Long.toString((long) d);
    case JNumber(var d) -> Double.toString(d);
    case JString(var s) -> quote(s);
    case JArray(var items) -> ...;
    case JObject(var members) -> ...;
};
```

**What changed in this preview.** An exhaustive `switch` over an enum that meets a constant added
after compilation throws `MatchException` (it used to be `IncompatibleClassChangeError`); type
arguments of generic record patterns are inferred in `case` labels too
(`case Result.Ok(var value)` for a `Result<String>`); the label grammar was simplified.
javac 20.0.2 crashes when two cases of one `switch` take the same generic record apart with
different component patterns (`case Box<?>(String s)` and `case Box<?>(var other)`), so
`RecordPatterns.classify` matches the whole box there and tests its content in the guard. Java 21
compiles both.
Parenthesized patterns still exist in Java 20 but were removed in 21, so they are not used here.

**Common mistakes.** An unguarded case before the guarded case of the same type (compile error:
dominated); forgetting that without `case null` the switch throws `NullPointerException`. Rendering
JSON with string concatenation: quotes, backslashes and control characters must be escaped (`quote`
does it), and `Infinity` and `NaN` are not JSON numbers, so `JNumber` refuses them.

## Virtual threads (JEP 436, PREVIEW)

**What it is.** Cheap, JDK-scheduled `Thread`s for blocking code: `Thread.ofVirtual()`,
`Thread.startVirtualThread`, `Executors.newVirtualThreadPerTaskExecutor()`,
`Executors.newThreadPerTaskExecutor(factory)`. The API is the same as in Java 19; the small APIs
that came with the first preview (`Thread.join(Duration)`, `Future.resultNow()`,
`ExecutorService.close()`...) are already final since Java 19.

```java
try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
    for (int i = 0; i < 10_000; i++) {
        int request = i;    // a lambda can only use a variable that never changes
        executor.submit(() -> { Thread.sleep(Duration.ofMillis(100)); return request; });
    }
}   // 10,000 blocking calls overlap: well under a second
```

**Common mistakes.** Pooling virtual threads; blocking inside `synchronized` (pins the carrier
in this release, use `ReentrantLock`); huge `ThreadLocal`s in millions of threads (scoped values
are the better fit).

## Foreign Function & Memory API (JEP 434, PREVIEW)

**What it is.** Safe off-heap memory and C calls without JNI. Changes from Java 19:
`MemorySession` was split into **`Arena`** (allocates, frees everything on `close()`) and
**`SegmentScope`** (`arena.scope()`, `SegmentScope.auto()`, `SegmentScope.global()`);
`MemoryAddress`/`Addressable` are gone (an address is a zero-length `MemorySegment`);
`SymbolLookup.lookup` became `find`.

```java
Linker linker = Linker.nativeLinker();
MethodHandle strlen = linker.downcallHandle(linker.defaultLookup().find("strlen").orElseThrow(),
        FunctionDescriptor.of(JAVA_LONG, ADDRESS));
try (Arena arena = Arena.openConfined()) {
    long n = (long) strlen.invokeExact(arena.allocateUtf8String("Hello, Panama"));   // 13
}
```

The lesson also sorts an array with C `qsort` and a **Java comparator passed as a C function
pointer** (an upcall stub, `ADDRESS.asUnbounded()` so the callback can read the ints).

**Common mistakes.** Using a segment after its arena closed (`IllegalStateException`), from
another thread with a confined arena (`WrongThreadException`) or past its end
(`IndexOutOfBoundsException`). Forgetting `--enable-native-access=ALL-UNNAMED` (warning). The API
changed again in 21 and became final in 22 (`Arena.ofConfined()`, `MemorySegment.Scope`).

## Named groups on MatchResult (API)

`MatchResult` snapshots (from `Matcher.toMatchResult()`, `Matcher.results()`,
`Scanner.findAll()`) can now be read by group name: `group("year")`, `start("year")`,
`end("day")`. `namedGroups()` (on `Pattern`, `Matcher`, `MatchResult`) gives the name-to-number
map, and `hasMatch()` asks whether there is a match instead of catching `IllegalStateException`.
A custom `MatchResult` that does not override `namedGroups()` throws
`UnsupportedOperationException` from the by-name methods.

## Access flags and class-file versions (API)

`Class.accessFlags()`, `Member.accessFlags()` and `Parameter.accessFlags()` return a
`Set<AccessFlag>` that is decoded for the right location: bit `0x0080` is `TRANSIENT` on a field
but `VARARGS` on a method (`Modifier.toString` prints "transient" for both), and class-file-only
flags such as `SYNTHETIC`, `BRIDGE` or `SUPER` finally have names. `ClassFileFormatVersion` maps
releases to class-file major versions (`RELEASE_20.major()` is 64, `fromMajor(61)` is
`RELEASE_17`). The integration test compiles a sample for `--release 8` and `--release 20` and
reads the versions back. Mistake to avoid: comparing flag sets of top-level classes exactly,
because javac sets `ACC_SUPER` on every class.

## Half-precision floats (API)

`Float.floatToFloat16(float)` rounds to IEEE 754 binary16 (round half to even) and returns the
16 bits as a `short`; `Float.float16ToFloat(short)` widens them back exactly. Half precision
halves the memory of ML weights or sensor data; it keeps about 3 significant digits, its
largest finite value is 65504 (larger values become infinity) and tiny values flush to zero.

## URL constructors deprecated (API)

All `java.net.URL` constructors are deprecated (not for removal): they parse leniently (a space
in a path is accepted) and validate nothing. Use `URI.create(text).toURL()` (strict RFC parsing,
`resolve`/`normalize` on the URI first) or the new `URL.of(URI, URLStreamHandler)` when a custom
handler is needed. Prefer `URI` as map/set keys: `URL.equals` can do DNS lookups.

## Unicode 15.0

`Character`, `String` case mapping and regex now know Unicode 15.0: 4,489 new characters,
including the Kawi and Nag Mundari scripts and CJK Extension H (`\p{IsKawi}` works).

## Behaviour changes (standard)

* `IdentityHashMap.remove(key, value)` and `replace(key, old, new)` compare the **value** with
  `==`, like the keys. An equal-but-different value object no longer removes or replaces.
* `Thread.stop()` throws `UnsupportedOperationException`; use interruption or a flag.

## javac -Xlint:lossy-conversions (tooling)

`byte b += 300` and `int total += 0.99` compile silently because a compound assignment has an
implicit narrowing cast. Java 20's javac warns about them with `-Xlint:lossy-conversions` (also
part of `-Xlint:all`). The integration test compiles `samples/lossy-conversions` with the JDK's
compiler and checks that exactly the two marked lines are reported. Mark a deliberate
narrowing with `@SuppressWarnings("lossy-conversions")`.

## Vector API (incubator, documented only)

**JEP 438, Vector API (fifth incubator)**, module `jdk.incubator.vector`: SIMD computations that
compile to vector instructions. Its API changes with every incubator, so this folder does not
pin code to it.

## How to run

Use the JDK named in `.java-version` (20). The preview examples make the build pass
`--enable-preview --add-modules jdk.incubator.concurrent`, which only works on exactly JDK 20.

```
JAVA_HOME=/path/to/jdk-20 make test               # unit + integration + regression
make test-unit | make test-integration | make test-regression
make golden                                       # rewrite tests/regression/golden/*.txt, then review the diff
mvn -q compile && java -cp target/classes com.tutorials.java20.regexnamedgroups.NamedGroups
java --enable-preview -cp target/classes com.tutorials.java20.preview.patternswitch.JsonRenderer
java --enable-preview --add-modules jdk.incubator.concurrent -cp target/classes \
     com.tutorials.java20.incubator.scopedvalues.ScopedValues
java --enable-preview --enable-native-access=ALL-UNNAMED -cp target/classes \
     com.tutorials.java20.preview.foreign.ForeignMemory
```

Without JDK 20 you can still check the standard examples on a newer JDK; the `no-preview`
profile leaves out the `preview` / `incubator` packages and flags:

```
JAVA_HOME=/path/to/jdk-21 mvn test -Pno-preview -Dmaven.compiler.release=20
```

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/`. From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java20.incubator.scopedvalues.ScopedValues   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make, with the JVM flags the test JVM gets from `pom.xml` (the Makefile's `JAVA_FLAGS`):

```bash
mvn -q compile && java --enable-preview --add-modules jdk.incubator.concurrent --enable-native-access=ALL-UNNAMED \
     -cp target/classes com.tutorials.java20.incubator.scopedvalues.ScopedValues
```

### Main class per feature

| Feature | Main class |
|---|---|
| Access flags and class-file versions | `com.tutorials.java20.accessflags.AccessFlags` |
| Behaviour changes | `com.tutorials.java20.changedbehaviour.ChangedBehaviour` |
| Half-precision floats | `com.tutorials.java20.halfprecision.HalfPrecision` |
| Scoped values | `com.tutorials.java20.incubator.scopedvalues.ScopedValues` |
| Structured concurrency | `com.tutorials.java20.incubator.structuredconcurrency.StructuredConcurrency` |
| `javac -Xlint:lossy-conversions` | `com.tutorials.java20.lossyconversions.LossyConversions` |
| Foreign Function & Memory API | `com.tutorials.java20.preview.foreign.ForeignMemory` |
| Pattern matching for `switch` | `com.tutorials.java20.preview.patternswitch.JsonRenderer` |
| Record patterns | `com.tutorials.java20.preview.recordpatterns.RecordPatterns` |
| Virtual threads | `com.tutorials.java20.preview.virtualthreads.VirtualThreads` |
| Named groups on `MatchResult` | `com.tutorials.java20.regexnamedgroups.NamedGroups` |
| Unicode 15.0 | `com.tutorials.java20.unicode15.Unicode15` |
| URL constructors deprecated | `com.tutorials.java20.urlfactory.UrlFactory` |

## Upgrading from Java 19

* **`Thread.stop()` throws `UnsupportedOperationException`** (it was deprecated since 1.2).
* **`IdentityHashMap.remove(k, v)` / `replace(k, v1, v2)` compare values by identity.**
* **`URL` constructors deprecated**: expect deprecation warnings; move to `URI.toURL()` / `URL.of`.
* **Unicode 15.0**: classification of new code points changes.
* **javac** has the new `lossy-conversions` lint; builds with `-Xlint:all -Werror` may start
  failing on old compound assignments.
* **Preview code must be revisited**: the FFM API changed shape (`Arena`/`SegmentScope`,
  `find`), named record patterns are gone, and the structured-concurrency/scoped-value incubator
  module is replaced by preview APIs in `java.lang` / `java.util.concurrent` in Java 21.

## Previews in this release

Record patterns, pattern matching for `switch`, virtual threads and the FFM API are previews;
scoped values and structured concurrency are in the incubator module `jdk.incubator.concurrent`.
Their classes compile and run only with `--enable-preview` (plus `--add-modules
jdk.incubator.concurrent`) on exactly JDK 20. They live in `com.tutorials.java20.preview` /
`com.tutorials.java20.incubator`, their tests in `tests/*/preview`, and their golden files
(`preview-*.txt`, `incubator-*.txt`) are checked by CI on JDK 20.
