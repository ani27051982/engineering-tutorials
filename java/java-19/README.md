# Java 19: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-19.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

Released **20 September 2022** (JSR 394). Java 19 is a **non-LTS** feature release: six months
of updates, then Java 20 replaced it. The LTS before it is Java 17, the next one Java 21.

Java 19 is the release where Project Loom and Project Panama first became usable: virtual
threads, structured concurrency and the Foreign Function & Memory API all appear here as
previews or incubators, together with record patterns and the third preview of pattern
matching for `switch`. The *standard* (final) additions are smaller but useful every day:
correctly pre-sized hash maps, `Future.state()/resultNow()`, `ExecutorService.close()`,
`Thread.join(Duration)`, `Locale.of`, bit compress/expand and `BigInteger.parallelMultiply`.

| Feature | JEP / API | Status | Package (`com.tutorials.java19.`) | Tests |
|---|---|---|---|---|
| Virtual threads | JEP 425, `Thread.ofVirtual()`, `Executors.newVirtualThreadPerTaskExecutor()` | **Preview** (1st) | `preview.virtualthreads` | `unit.preview.VirtualThreadsTest`, `integration.preview.VirtualThreadHttpIntegrationTest`, `regression.preview.*` |
| Structured concurrency | JEP 428, `jdk.incubator.concurrent.StructuredTaskScope` | **Incubator** (1st) | `incubator.structuredconcurrency` | `unit.preview.StructuredConcurrencyTest`, `integration.preview.StructuredFanOutIntegrationTest`, `regression.preview.PreviewGoldenOutputTest` |
| Record patterns | JEP 405 | **Preview** (1st) | `preview.recordpatterns` | `unit.preview.RecordPatternsTest`, `integration.preview.StructuredFanOutIntegrationTest`, `regression.preview.*` |
| Pattern matching for `switch` | JEP 427 | **Preview** (3rd) | `preview.patternswitch` | `unit.preview.ExpressionEvaluatorTest`, `integration.preview.VirtualThreadHttpIntegrationTest`, `regression.preview.*` |
| Foreign Function & Memory API | JEP 424, `java.lang.foreign` | **Preview** (1st) | `preview.foreign` | `unit.preview.ForeignMemoryTest`, `regression.preview.*` |
| Pre-sized hash collections | `HashMap.newHashMap`, `HashSet.newHashSet`, `LinkedHashMap/LinkedHashSet/WeakHashMap.new...` | Standard (API) | `collectionsizing` | `PresizedCollectionsTest`, `ReportPipelineIntegrationTest`, `BehaviourRegressionTest` |
| Future state + closeable executors | `Future.state/resultNow/exceptionNow`, `ExecutorService.close` | Standard (API) | `futurestate` | `FutureStatesTest`, `ReportPipelineIntegrationTest`, `BehaviourRegressionTest` |
| Thread API additions | `Thread.join(Duration)`, `Thread.sleep(Duration)`, `threadId()`, `WrongThreadException` | Standard (API) | `threadapis` | `ThreadApisTest`, `BehaviourRegressionTest` |
| Locale factories + localized skeletons | `Locale.of(...)`, `DateTimeFormatter.ofLocalizedPattern` | Standard (API) | `localefactory` | `LocaleFactoryTest`, `ReportPipelineIntegrationTest`, `BehaviourRegressionTest` |
| Bits and numbers | `Integer/Long.compress/expand`, `Math.TAU`, `Double/Float.PRECISION`, `BigInteger.parallelMultiply`, `BigDecimal.TWO` | Standard (API) | `numerics` | `BitsAndNumbersTest`, `BehaviourRegressionTest` |
| Unicode 14 + console encodings | Unicode 14.0, `stdout.encoding` / `stderr.encoding` | Standard | `unicodeandconsole` | `UnicodeAndConsoleTest`, `BehaviourRegressionTest` |
| Small API additions | `Objects.toIdentityString`, `Random.from`, `HttpClient.Builder.localAddress` | Standard (API) | `smallapis` | `SmallApiAdditionsTest` |
| Vector API | JEP 426 | Incubator (4th), `jdk.incubator.vector` | none (see below) | none |
| Linux/RISC-V port | JEP 422 | JVM / tooling, no code | none | none |

Every package has one class with small static methods, a `demo(PrintStream)` that prints a
deterministic walkthrough (compared with `tests/regression/golden/<name>.txt`) and a `main`.
Preview and incubator lines start with a status tag such as `[PREVIEW in Java 19, JEP 425]`.

## Virtual threads (JEP 425, PREVIEW)

**What it is.** A `Thread` implemented by the JDK instead of the OS. When a virtual thread
blocks (sleep, socket read, lock wait) it is unmounted from its carrier OS thread, which runs
another virtual thread meanwhile. Millions can exist at once.

**The problem it solves.** Thread-per-request code is the simplest to write and debug, but OS
threads are expensive (a megabyte of stack, a few thousand per machine), so servers ran out of
threads long before they ran out of CPU and had to switch to asynchronous callback code.

```java
try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
    for (int i = 0; i < 10_000; i++) {
        int request = i;    // a lambda can only use a variable that never changes
        executor.submit(() -> { Thread.sleep(Duration.ofMillis(100)); return request; });
    }
} // close() waits for all 10,000 tasks: well under a second, not minutes

Thread t = Thread.ofVirtual().name("worker-", 1).start(task);   // builder API
```

**When to use it.** Many concurrent tasks that mostly wait on I/O: HTTP handlers, JDBC calls,
fan-out to services. Not for CPU-bound number crunching (that still needs about one thread per
core).

**Common mistakes.** Pooling virtual threads (they are cheap: create one per task). Blocking
inside `synchronized` or a native call, which *pins* the carrier in this release (use
`ReentrantLock`). Expecting `setDaemon(false)` to work (virtual threads are always daemons, it
throws `IllegalArgumentException`). Storing large objects in `ThreadLocal`s of millions of threads.

## Structured concurrency (JEP 428, INCUBATOR)

**What it is.** `StructuredTaskScope` (module `jdk.incubator.concurrent`) gives concurrent
subtasks the shape of a block: they are forked inside a scope and the scope cannot be left
until every subtask has finished. `ShutdownOnFailure` cancels the siblings on the first error;
`ShutdownOnSuccess` keeps the first result and cancels the rest.

**The problem it solves.** With a plain executor, a failed subtask leaves its siblings running
(thread leaks), cancellation is not propagated, and thread dumps do not show which task
started which.

```java
try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
    Future<String> user = scope.fork(() -> fetchUser(id));
    Future<Integer> orders = scope.fork(() -> fetchOpenOrders(id));
    scope.join();           // wait for both (or the first failure)
    scope.throwIfFailed();  // ExecutionException carrying the subtask's exception
    return new Dashboard(user.resultNow(), orders.resultNow());
}
```

**When to use it.** A request that needs several independent calls whose results are combined.

**Common mistakes.** Forgetting `join()` before reading results (`resultNow()` throws
`IllegalStateException`), forking from a thread that does not own the scope, and leaving out
the module flag: `--add-modules jdk.incubator.concurrent` (plus `--enable-preview`, because
the subtasks are virtual threads). The API changed a lot later: Java 21 moved it to
`java.util.concurrent` as a preview where `fork` returns a `Subtask`.

## Record patterns (JEP 405, PREVIEW)

**What it is.** A pattern that takes a record apart into its components, and can nest:

```java
if (o instanceof Rectangle(ColoredPoint(Point(var x, var y), Color c), ColoredPoint lr)) {
    return c + " at (" + x + "," + y + ")";
}
return switch (o) {
    case Point(int x, int y) when x == 0 && y == 0 -> "origin";
    case Point(int x, int y) -> "elsewhere (" + x + "," + y + ")";
    default -> "not a point";
};
```

**The problem it solves.** `instanceof` plus a chain of accessor calls to reach the data you
actually want. Together with sealed types this is the base of "data-oriented programming".

**When to use it.** Navigating nested immutable data: ASTs, messages, events, geometry.

**Common mistakes.** In Java 19 a generic record pattern needs explicit type arguments
(`Box<String>(var s)`, inference came in Java 20). A record pattern never matches `null`
itself, but a `var` (or other unconditional) component pattern does match a `null` component.
Java 19 also allowed a *named* record pattern (`Point(int x, int y) p`), which Java 20 removed,
so it is not used here.

## Pattern matching for switch (JEP 427, PREVIEW)

**What it is.** The third preview of type patterns in `case` labels. What changed since Java 18:
guards are written with the contextual keyword `when` (no more `&&`), and a type pattern that
covers the whole selector type (`case Object o` in a switch over an `Object`) no longer matches
`null`: without `case null` the switch throws `NullPointerException`. As before, `case null` can be
combined with `default` as `case null, default ->`.

```java
return switch (expr) {
    case Mul m when isConst(m.right(), 0) -> new Const(0);         // guarded first
    case Neg n when n.operand() instanceof Neg inner -> simplify(inner.operand());
    case Mul m -> new Mul(simplify(m.left()), simplify(m.right()));
    case Add a -> new Add(simplify(a.left()), simplify(a.right()));
    case Neg n -> new Neg(simplify(n.operand()));
    case Const c -> c;                                             // sealed: no default
};
```

**The problem it solves.** `if/else instanceof` chains, and switches over sealed hierarchies
whose completeness the compiler can now check.

**Common mistakes.** An unguarded case placed before the guarded case of the same type (compile
error: dominated). Forgetting that a switch without `case null` still throws
`NullPointerException`. In Java 19 an exhaustive switch that meets an unknown subtype at run
time throws `MatchException` (new, preview).

## Foreign Function & Memory API (JEP 424, PREVIEW)

**What it is.** `java.lang.foreign`: off-heap memory (`MemorySegment`) whose lifetime is
controlled by a `MemorySession`, struct layouts (`MemoryLayout`) with `VarHandle` field access,
and `Linker`, which turns a C function into a `MethodHandle` with no C glue code.

```java
Linker linker = Linker.nativeLinker();
MethodHandle strlen = linker.downcallHandle(
        linker.defaultLookup().lookup("strlen").orElseThrow(),
        FunctionDescriptor.of(JAVA_LONG, ADDRESS));
try (MemorySession session = MemorySession.openConfined()) {
    MemorySegment cString = session.allocateUtf8String("Hello, Panama");
    long length = (long) strlen.invokeExact((Addressable) cString);   // 13
}   // native memory freed here
```

**The problem it solves.** JNI needs hand-written C and a native build per platform;
`ByteBuffer` is limited to 2 GB and cannot be freed deterministically; `sun.misc.Unsafe` is
unsupported and unsafe.

**When to use it.** Calling native libraries, large off-heap data, memory-mapped files.

**Common mistakes.** Using a segment after its session closed (`IllegalStateException`), from
another thread with a confined session (`WrongThreadException`, new in 19) or past its end
(`IndexOutOfBoundsException`): all are caught, none crash the JVM. `invokeExact` needs the
exact parameter types (`Addressable` here). Linker methods are "restricted": pass
`--enable-native-access=ALL-UNNAMED` to avoid the warning. This API changed in every release
until Java 22 (Java 20 replaced `MemorySession` with `Arena`/`SegmentScope`, see `java/java-20`).

## Pre-sized hash collections (API)

`new HashMap<>(n)` takes a bucket *capacity*, not an entry count: with load factor 0.75,
`new HashMap<>(100)` still resizes at the 97th entry. `HashMap.newHashMap(100)` computes a
capacity big enough for 100 entries. Same for `HashSet.newHashSet`, `LinkedHashMap`,
`LinkedHashSet` and `WeakHashMap`. Mistake to avoid: assuming the old constructor meant
entries; negative sizes throw `IllegalArgumentException`.

## Future state and ExecutorService.close (API)

```java
switch (future.state()) {                 // RUNNING, SUCCESS, FAILED, CANCELLED
    case SUCCESS -> use(future.resultNow());          // no checked exceptions
    case FAILED -> log(future.exceptionNow());        // the cause itself, not wrapped
    default -> { }
}
try (ExecutorService pool = Executors.newFixedThreadPool(4)) { ... }   // close() = shutdown + await
```

`resultNow()` / `exceptionNow()` throw `IllegalStateException` in any other state; use them
after you know the future finished (after `invokeAll`, `join`, a closed executor).
`ForkJoinPool.commonPool().close()` does nothing, because the pool is shared.

## Thread API additions (API)

`Thread.join(Duration)` returns whether the thread terminated in time (no extra `isAlive()`),
`Thread.sleep(Duration)` replaces the millis/nanos pair, and the final `threadId()` replaces the
overridable, now deprecated `getId()`. `join(Duration)` on a thread that was never started throws
`IllegalThreadStateException`.

## Locale factories and localized skeletons (API)

`Locale.of("en", "US")` replaces the deprecated `new Locale("en", "US")` constructors.
`DateTimeFormatter.ofLocalizedPattern("yMd")` takes a *skeleton* (which fields), and the
locale's CLDR data chooses order and punctuation: `9/20/2022` in `en-US`, `20.9.2022` in
`de-DE`. Always set the locale explicitly (`withLocale`) or the output depends on the machine.

## Bits and numbers (API)

`Integer.compress(value, mask)` gathers the bits selected by the mask into the low end and
`expand` scatters them back (x86 `PEXT`/`PDEP`): handy for bit-packed formats such as RGB565.
`Math.TAU` is 2π, `Double.PRECISION` is 53, `BigInteger.parallelMultiply` gives the same result
as `multiply` but uses the fork/join pool for very large numbers, `BigDecimal.TWO` joins `ONE`
and `TEN`.

## Unicode 14 and console encodings

Unicode 14.0 adds 838 characters, including the scripts Vithkuqi, Toto, Tangsa, Cypro-Minoan and
Old Uyghur; `Character`, `String` case mapping and regex (`\p{IsVithkuqi}`) know them.
`stdout.encoding` / `stderr.encoding` name the charset `System.out` / `System.err` use, and
setting them on the command line changes it (the regression test runs a child JVM with
`-Dstdout.encoding=UTF-16BE` and checks the raw bytes). The only value the Java 19 documentation
supports there is `UTF-8`; any other, like the one in this experiment, is "undefined behavior".

## Small API additions

`Objects.toIdentityString(o)` gives `Class@hash` even when `toString` is overridden;
`Random.from(RandomGenerator)` adapts any Java 17 generator to legacy `Random` APIs (its
`setSeed` throws `UnsupportedOperationException`); `HttpClient.Builder.localAddress` chooses the
local address the client binds to.

## Vector API (incubator) and RISC-V port (documented only)

* **JEP 426, Vector API (fourth incubator)**, module `jdk.incubator.vector`: SIMD computations
  that compile to vector instructions. Its API changes with each incubator, so this folder does
  not pin code to it.
* **JEP 422, Linux/RISC-V port**: the JDK builds and runs on 64-bit RISC-V. JVM / tooling, no code.

## How to run

Use the JDK named in `.java-version` (19). The preview examples make the build pass
`--enable-preview --add-modules jdk.incubator.concurrent`, which only works on exactly JDK 19.

```
JAVA_HOME=/path/to/jdk-19 make test               # unit + integration + regression
make test-unit | make test-integration | make test-regression
make golden                                       # rewrite tests/regression/golden/*.txt, then review the diff
mvn -q compile && java -cp target/classes com.tutorials.java19.collectionsizing.PresizedCollections
java --enable-preview -cp target/classes com.tutorials.java19.preview.virtualthreads.VirtualThreads
java --enable-preview --add-modules jdk.incubator.concurrent -cp target/classes \
     com.tutorials.java19.incubator.structuredconcurrency.StructuredConcurrency
java --enable-preview --enable-native-access=ALL-UNNAMED -cp target/classes \
     com.tutorials.java19.preview.foreign.ForeignMemory
```

Without JDK 19 you can still check the standard examples on a newer JDK; the `no-preview`
profile leaves out the `preview` / `incubator` packages and flags:

```
JAVA_HOME=/path/to/jdk-21 mvn test -Pno-preview -Dmaven.compiler.release=19
```

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/` (the child-JVM entry points marked
in the table print what the integration tests check instead). From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java19.preview.virtualthreads.VirtualThreads   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make, with the JVM flags the test JVM gets from `pom.xml` (the Makefile's `JAVA_FLAGS`):

```bash
mvn -q compile && java --enable-preview --add-modules jdk.incubator.concurrent --enable-native-access=ALL-UNNAMED \
     -cp target/classes com.tutorials.java19.preview.virtualthreads.VirtualThreads
```

`StdoutEncodingProbe` is the child JVM of the console-encoding example; on its own it prints
your terminal's `stdout.encoding`. The regression test starts it with `-Dstdout.encoding=UTF-16BE`.

### Main class per feature

| Feature | Main class |
|---|---|
| Pre-sized hash collections | `com.tutorials.java19.collectionsizing.PresizedCollections` |
| Future state + closeable executors | `com.tutorials.java19.futurestate.FutureStates` |
| Structured concurrency | `com.tutorials.java19.incubator.structuredconcurrency.StructuredConcurrency` |
| Locale factories + localized skeletons | `com.tutorials.java19.localefactory.LocaleFactory` |
| Bits and numbers | `com.tutorials.java19.numerics.BitsAndNumbers` |
| Foreign Function & Memory API | `com.tutorials.java19.preview.foreign.ForeignMemory` |
| Pattern matching for `switch` | `com.tutorials.java19.preview.patternswitch.ExpressionEvaluator` |
| Record patterns | `com.tutorials.java19.preview.recordpatterns.RecordPatterns` |
| Virtual threads | `com.tutorials.java19.preview.virtualthreads.VirtualThreads` |
| Small API additions | `com.tutorials.java19.smallapis.SmallApiAdditions` |
| Thread API additions | `com.tutorials.java19.threadapis.ThreadApis` |
| Unicode 14 + console encodings: `stdout.encoding` probe (child-JVM probe) | `com.tutorials.java19.unicodeandconsole.StdoutEncodingProbe` |
| Unicode 14 + console encodings | `com.tutorials.java19.unicodeandconsole.UnicodeAndConsole` |

## Upgrading from Java 18

* **`Double.toString` / `Float.toString` changed** to the shortest decimal that round-trips:
  `2e23` now prints `2.0E23` instead of `1.9999999999999998E23`. Tests that compare printed
  doubles may need new expected values.
* **`Locale` constructors deprecated**: use `Locale.of`, `Locale.forLanguageTag` or the builder.
* **`Thread.getId()` deprecated** in favour of `threadId()`. **Thread groups degraded**: they
  can no longer be destroyed (`destroy()` does nothing) and their daemon status has no effect.
* **`ExecutorService` is `AutoCloseable`**: an implementation that already had a `close()`
  method with other semantics now overrides the default one.
* **Unicode 14.0**: character classification and case mapping give new answers for new code points.
* **Pattern matching for `switch` syntax changed** (preview): `&&` guards became `when` guards.
* Finalization stays deprecated for removal (Java 18), and the Security Manager stays disallowed
  by default.

## Previews in this release

Virtual threads, record patterns, pattern matching for `switch` and the FFM API are previews;
structured concurrency is an incubator module. Their classes compile and run only with
`--enable-preview` (and `--add-modules jdk.incubator.concurrent`) on exactly JDK 19, and their
APIs changed in later releases. They live in `com.tutorials.java19.preview` /
`com.tutorials.java19.incubator`, their tests in `tests/*/preview`, and their golden files
(`preview-*.txt`, `incubator-*.txt`) were written by hand and are checked by CI on JDK 19.
