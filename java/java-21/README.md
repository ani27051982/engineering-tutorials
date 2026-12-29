# Java 21: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-21.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

Java 21 was released on **19 September 2023**. It is a **long-term support (LTS)** release, the
successor of Java 17 for most production teams. Its headline is Project Loom's **virtual threads**,
plus the completion of the "data-oriented programming" trio (records, sealed types, pattern
matching) with **record patterns** and **pattern matching for switch**, and **sequenced
collections**. It also carries a large batch of previews that later became standard.

Every example lives in `src/main/java/com/tutorials/java21/<feature>/`, has a deterministic
`demo(PrintStream)` and a `main`, and is covered by unit, integration and regression tests.

## Features

| Feature | JEP / API | Status in 21 | Package | Tests |
|---|---|---|---|---|
| Virtual threads | JEP 444 | Standard | `virtualthreads` | `VirtualThreadsExampleTest`, `HttpVirtualThreadsIntegrationTest`, `OrderPipelineIntegrationTest` |
| Record patterns | JEP 440 | Standard | `recordpatterns` | `RecordPatternsExampleTest`, `OrderPipelineIntegrationTest` |
| Pattern matching for switch | JEP 441 | Standard | `switchpatterns` | `SwitchPatternsExampleTest`, `OrderPipelineIntegrationTest` |
| Sequenced collections | JEP 431 | Standard | `sequencedcollections` | `SequencedCollectionsExampleTest`, `OrderPipelineIntegrationTest` |
| Key Encapsulation Mechanism API | JEP 452 | Standard | `kem` | `KemExampleTest` |
| String `indexOf(ch, from, to)`, `splitWithDelimiters`, `StringBuilder.repeat` | API | Standard | `stringapis` | `StringApisExampleTest` |
| `Character.isEmoji` and friends, `\p{IsEmoji}` | API | Standard | `emoji` | `EmojiExampleTest` |
| `Math.clamp` | API | Standard | `mathclamp` | `MathClampExampleTest` |
| `Collections.shuffle(List, RandomGenerator)` | API | Standard | `shuffle` | `ShuffleExampleTest` |
| `HttpClient` is `AutoCloseable` | API | Standard | `httpclient` | `HttpClientCloseExampleTest`, `HttpVirtualThreadsIntegrationTest` |
| Generational ZGC | JEP 439 | JVM option | `generationalzgc` | `GenerationalZgcExampleTest`, `JvmFeaturesIntegrationTest` |
| Prepare to disallow dynamic loading of agents | JEP 451 | JVM / tooling | (none) | `JvmFeaturesIntegrationTest` |
| Deprecate the Windows 32-bit x86 port for removal | JEP 449 | JVM / tooling, no code | (none) | (none) |
| String templates | JEP 430 | **Preview** (1st) | `stringtemplates` | `StringTemplatesExampleTest`, `ScopedStructuredIntegrationTest` |
| Unnamed patterns and variables | JEP 443 | **Preview** (1st) | `unnamed` | `UnnamedPatternsExampleTest` |
| Unnamed classes and instance main methods | JEP 445 | **Preview** (1st) | `instancemain` + `samples/instancemain` | `InstanceMainExampleTest`, `SourceLauncherIntegrationTest` |
| Structured concurrency | JEP 453 | **Preview** (1st as an API, after two incubators) | `structuredconcurrency` | `StructuredConcurrencyExampleTest`, `ScopedStructuredIntegrationTest` |
| Scoped values | JEP 446 | **Preview** (1st, after one incubator) | `scopedvalues` | `ScopedValuesExampleTest`, `ScopedStructuredIntegrationTest` |
| Foreign Function & Memory API | JEP 442 | **Preview** (3rd) | `ffm` | `ForeignMemoryExampleTest`, `OffHeapVectorIntegrationTest` |
| Vector API | JEP 448 | **Incubator** (6th) | `vectorapi` | `VectorApiExampleTest`, `OffHeapVectorIntegrationTest` |

Every demo is also checked line by line against `tests/regression/golden/<name>.txt`
(`GoldenOutputTest`), and `BehaviourRegressionTest` pins easy-to-break behaviour.

## Virtual threads (JEP 444, standard)

**What it is.** A `Thread` that is not tied to an OS thread. When it blocks (sleep, socket I/O,
`BlockingQueue`, `ReentrantLock`) the JDK unmounts it from its carrier thread, which then runs
another virtual thread.

**Problem it solves.** Thread-per-request servers ran out of OS threads at a few thousand
concurrent requests, so people moved to reactive/asynchronous code that is hard to read, debug and
profile. Virtual threads make blocking cheap, so the simple style scales to hundreds of thousands
of concurrent tasks.

```java
try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
    for (int i = 0; i < 10_000; i++) {
        int request = i;    // a lambda can only use a variable that never changes
        executor.submit(() -> { Thread.sleep(Duration.ofMillis(50)); return request; });
    }
} // close() waits for all tasks; 10 000 sleeps overlap, so this takes a fraction of a second
Thread t = Thread.ofVirtual().name("worker-", 0).start(task);
```

**When to use it.** Many concurrent tasks that mostly *wait* (HTTP calls, database queries,
messaging). Not for CPU-bound work: there are still only as many carriers as cores.

**Common mistakes.**
- Pooling virtual threads. They are cheap; create one per task. Limit concurrency to a scarce
  resource with a `Semaphore`, not with a small pool.
- Long blocking calls inside `synchronized` **pin** the carrier in Java 21 (fixed for most cases
  in Java 24, JEP 491). Use `ReentrantLock` around blocking I/O (see `incrementUnderReentrantLock`).
- Heavy `ThreadLocal` caches: with a million threads you get a million copies. See scoped values.
- Virtual threads are always daemon threads with normal priority; `setDaemon(false)` throws.

## Record patterns (JEP 440, standard)

**What it is.** Deconstruct a record in `instanceof` or `case`: `obj instanceof Line(Point(var x1, var y1), Point end)`.

**Problem it solves.** Type test + cast + accessor calls, repeated for every nesting level.

```java
if (obj instanceof Line(Point(var x1, var y1), Point(var x2, var y2))) {
    return Math.abs(x1 - x2) + Math.abs(y1 - y2);
}
```

**When to use it.** Whenever code branches on the *shape* of data held in records, especially
with sealed hierarchies.

**Common mistakes.** On a `Box<?>` the nested pattern `Box(String s)` does **not** match a `null`
component; only `var` and types that cover the whole component type do (`Box(String s)` on a
`Box<String>` matches it). Record patterns never match a `null` object. (Record
patterns in enhanced `for` loops were in the Java 20 preview and were dropped in 21.)

## Pattern matching for switch (JEP 441, standard)

**What it is.** `case` labels with type and record patterns, `when` guards, `case null`, and
exhaustiveness checking over sealed hierarchies.

```java
return switch (shape) {
    case null -> "no shape";
    case Rectangle r when r.width() == r.height() -> "square";
    case Rectangle r -> "rectangle";
    case Circle c -> "circle";
    case Triangle t -> "triangle";      // no default: the sealed interface is fully covered
};
```

Qualified enum constants are new too: `case Compass.NORTH, Vertical.UP -> ...` when the selector is
a sealed interface implemented by several enums.

**When to use it.** Replace `instanceof` chains and the visitor pattern over sealed types.

**Common mistakes.**
- Forgetting that a switch without `case null` still throws `NullPointerException` on `null`.
- Ordering: a guarded case must come *before* the unguarded case of the same type, or the compiler
  reports it as dominated.
- Adding `default` to a switch over a sealed type: it silences the exhaustiveness check you wanted.

## Sequenced collections (JEP 431, standard)

**What it is.** `SequencedCollection`, `SequencedSet`, `SequencedMap`: uniform `getFirst/getLast`,
`addFirst/addLast`, `removeFirst/removeLast`, `reversed()`, and for maps `firstEntry`,
`lastEntry`, `pollFirstEntry`, `putFirst`, `putLast`.

```java
list.getLast();                       // instead of list.get(list.size() - 1)
linkedHashSet.getLast();              // previously needed a full iteration
linkedHashMap.putFirst("a", 1);
for (var e : map.reversed().entrySet()) { ... }
```

**When to use it.** Any code that cares about first/last or reverse order.

**Common mistakes.** `reversed()` is a *view*, not a copy: writes go through. `addFirst` on
`TreeSet`/`TreeMap.putFirst` throws `UnsupportedOperationException` (the comparator owns the
order). `List.of(...).removeFirst()` throws because the list is immutable.

## Key Encapsulation Mechanism API (JEP 452, standard)

**What it is.** `javax.crypto.KEM`: the sender calls `newEncapsulator(publicKey).encapsulate()`
and gets a fresh secret key plus a short *encapsulation*; the receiver turns the encapsulation
back into the same key with `newDecapsulator(privateKey).decapsulate(bytes)`. The JDK implements
DHKEM (RFC 9180) over X25519, X448 and the NIST curves.

**Problem it solves.** KEMs are the core of HPKE and of post-quantum cryptography (ML-KEM followed
in Java 24); before 21 there was no standard API, so each provider invented one.

```java
KEM kem = KEM.getInstance("DHKEM");
KEM.Encapsulated sent = kem.newEncapsulator(receiver.getPublic()).encapsulate(0, 16, "AES");
SecretKey key = kem.newDecapsulator(receiver.getPrivate()).decapsulate(sent.encapsulation(), 0, 16, "AES");
```

**Common mistakes.** Treating the encapsulation as secret (it is not; the key is). Reusing a
derived key with a fixed IV for more than one message.

## New core APIs

- **String / StringBuilder** (`stringapis`): `indexOf(ch, begin, end)` and `indexOf(str, begin, end)`
  search a window and *throw* on an illegal range (the old `indexOf(ch, from)` clamps silently);
  `splitWithDelimiters(regex, limit)` keeps the separators; `StringBuilder.repeat(cs, n)` and
  `repeat(codePoint, n)`.
- **Emoji** (`emoji`): `Character.isEmoji`, `isEmojiPresentation`, `isEmojiModifier`,
  `isEmojiModifierBase`, `isEmojiComponent`, `isExtendedPictographic`, and the same properties in
  regex (`\p{IsEmoji_Presentation}`). Mistake to avoid: digits, `#` and `*` *are* emoji.
- **`Math.clamp`** (`mathclamp`): `Math.clamp(value, min, max)` for long, float and double, and
  `clamp(long, int, int)`, which returns an int: it serves int values (they widen to long) and safe
  narrowing. All throw if `min > max`.
- **`Collections.shuffle(List, RandomGenerator)`** (`shuffle`): shuffle with the Java 17 generators
  (e.g. a seeded `SplittableRandom`) for reproducible results.
- **`HttpClient` is `AutoCloseable`** (`httpclient`): `close()`, `shutdown()`, `shutdownNow()`,
  `awaitTermination(Duration)`, `isTerminated()`; use it in try-with-resources.

## Generational ZGC (JEP 439, JVM option)

ZGC (sub-millisecond pauses) can now split the heap into a young and an old generation:
`java -XX:+UseZGC -XX:+ZGenerational ...`. Most objects die young, so generational ZGC uses
less CPU and memory for the same allocation rate. There is no Java API; `GenerationalZgcExample`
identifies the mode from the GC MXBean names (`ZGC Minor Cycles` etc. vs `ZGC Cycles`), and
`JvmFeaturesIntegrationTest` starts child JVMs with both settings to prove it. In Java 23 the
generational mode became the default (JEP 474), and in Java 24 the old mode was removed.

## JVM / tooling, no code

- **JEP 451, prepare to disallow dynamic agent loading.** Loading an agent into a *running* JVM
  (Attach API) now prints a warning. Start-up agents (`-javaagent`) are unaffected. Pass
  `-XX:+EnableDynamicAgentLoading` to silence the warning when a tool really needs it.
  `JvmFeaturesIntegrationTest` checks that the flag exists and still defaults to `true`.
- **JEP 449, deprecate the Windows 32-bit x86 port for removal.** Nothing to code; it was removed in Java 24.

## Previews in this release

Preview features are complete but not final. They must be enabled with `--enable-preview` at
compile *and* run time, and the class files only run on **exactly this JDK (21)**. That is why this
module pins Java 21 in `.java-version` and why `pom.xml` passes `--enable-preview` to javac and
surefire.

### String templates (JEP 430, preview; withdrawn later)

```java
String s = STR."\{a} + \{b} = \{a + b}";                 // STR is imported automatically
String row = FMT."%-8s\{item}|%8.2f\{price}";             // import static java.util.FormatProcessor.FMT
var SQL = StringTemplate.Processor.of(t -> escape(t));  // custom processors see fragments and values
```

The point was safety: a processor receives the literal *fragments* and the *values* separately,
so it can escape values (SQL, JSON) in a way plain concatenation never can. **This feature was
re-previewed in Java 22 and withdrawn in Java 23**; it does not exist in later JDKs. It stays here
as a reminder that previews can disappear.

### Unnamed patterns and variables (JEP 443, preview; standard in 22)

`_` for things you must declare but never use: `catch (NumberFormatException _)`,
`for (var _ : items)`, `(k, _) -> k`, `case Point(var x, _)`, `case Square _, Triangle _ ->`.

### Unnamed classes and instance main methods (JEP 445, preview)

A source file can be just `void main() { System.out.println("Hi"); }`. See
`samples/instancemain/`; `SourceLauncherIntegrationTest` runs them with
`java --enable-preview --source 21 samples/instancemain/HelloUnnamed.java`. Renamed "implicitly
declared classes" in Java 22 and final in Java 25.

### Structured concurrency (JEP 453, preview)

`StructuredTaskScope.ShutdownOnFailure` ("all must succeed") and `ShutdownOnSuccess` ("first
answer wins"): forked subtasks cannot outlive the try block, failures cancel siblings, and
`fork` returns a `Subtask` (new in 21). The API was redesigned in Java 25.

### Scoped values (JEP 446, preview)

`ScopedValue.where(USER, "alice").run(() -> ...)`: immutable, bounded-lifetime context that
subtasks forked in a `StructuredTaskScope` inherit; the replacement for many `ThreadLocal` uses.

### Foreign Function & Memory API (JEP 442, third preview)

`Arena`, `MemorySegment`, `MemoryLayout`, `Linker`: off-heap memory with deterministic freeing and
bounds checks, and calls to C without JNI (`strlen` in the example). Method names differ from the
final Java 22 API (`allocateUtf8String` here, `allocateFrom` in 22). Run with
`--enable-native-access=ALL-UNNAMED` to avoid the restricted-method warning.

### Vector API (JEP 448, sixth incubator)

SIMD with `IntVector`/`FloatVector` and `VectorSpecies.SPECIES_PREFERRED`, plus a scalar tail.
Incubator modules need `--add-modules jdk.incubator.vector` at compile and run time.

**Common mistakes.** `IntVector.reduceLanes(ADD)` adds in `int` and returns an `int`, so it wraps like any
`int` sum. Adding its result to a `long` comes too late. `VectorApiExample.sum` returns an `int`, so there it
matches the scalar loop; `OffHeapVectorIntegrationTest` needs a `long` and widens the lanes first with
`convertShape(VectorOperators.I2L, ...)`: one vector of ints becomes two vectors of longs. Small numbers
do not show the difference, so test with values near `Integer.MAX_VALUE`.

## How to run

Use the JDK named in `.java-version` (21):

```bash
export JAVA_HOME=/path/to/jdk-21
make test               # unit + integration + regression
make test-unit          # one test class per feature
make test-integration   # features combined; launches child JVMs and the source launcher
make test-regression    # golden demo output + behaviour pins
make golden             # rewrite tests/regression/golden/*.txt, then review the diff
make run DEMO=com.tutorials.java21.switchpatterns.SwitchPatternsExample
```

Or by hand after `mvn -q compile`:

```bash
java --enable-preview --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
     -cp target/classes com.tutorials.java21.virtualthreads.VirtualThreadsExample
```

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/`. From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java21.virtualthreads.VirtualThreadsExample   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make, with the JVM flags the test JVM gets from `pom.xml` (the Makefile's `JAVA_FLAGS`):

```bash
mvn -q compile && java --enable-preview --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
     -cp target/classes com.tutorials.java21.virtualthreads.VirtualThreadsExample
```

### Main class per feature

| Feature | Main class |
|---|---|
| `Character.isEmoji` and friends, `\p{IsEmoji}` | `com.tutorials.java21.emoji.EmojiExample` |
| Foreign Function & Memory API | `com.tutorials.java21.ffm.ForeignMemoryExample` |
| Generational ZGC | `com.tutorials.java21.generationalzgc.GenerationalZgcExample` |
| `HttpClient` is `AutoCloseable` | `com.tutorials.java21.httpclient.HttpClientCloseExample` |
| Unnamed classes and instance main methods | `com.tutorials.java21.instancemain.InstanceMainExample` |
| Key Encapsulation Mechanism API | `com.tutorials.java21.kem.KemExample` |
| `Math.clamp` | `com.tutorials.java21.mathclamp.MathClampExample` |
| Record patterns | `com.tutorials.java21.recordpatterns.RecordPatternsExample` |
| Scoped values | `com.tutorials.java21.scopedvalues.ScopedValuesExample` |
| Sequenced collections | `com.tutorials.java21.sequencedcollections.SequencedCollectionsExample` |
| `Collections.shuffle(List, RandomGenerator)` | `com.tutorials.java21.shuffle.ShuffleExample` |
| String `indexOf(ch, from, to)`, `splitWithDelimiters`, `StringBuilder.repeat` | `com.tutorials.java21.stringapis.StringApisExample` |
| String templates | `com.tutorials.java21.stringtemplates.StringTemplatesExample` |
| Structured concurrency | `com.tutorials.java21.structuredconcurrency.StructuredConcurrencyExample` |
| Pattern matching for switch | `com.tutorials.java21.switchpatterns.SwitchPatternsExample` |
| Unnamed patterns and variables | `com.tutorials.java21.unnamed.UnnamedPatternsExample` |
| Vector API | `com.tutorials.java21.vectorapi.VectorApiExample` |
| Virtual threads | `com.tutorials.java21.virtualthreads.VirtualThreadsExample` |

## Upgrading from Java 20

- Record patterns in enhanced `for` loops (a Java 20 preview) were removed.
- `StructuredTaskScope.fork` now returns `Subtask` instead of `Future`.
- New default methods from sequenced collections (`getFirst`, `reversed`, ...) can clash with
  methods of the same name in your own collection classes (source or binary incompatibility).
- `Thread.sleep(millis, nanos)` really sleeps sub-millisecond on Linux/macOS.
- Removed: `java.lang.Compiler`, `ThreadGroup.allowThreadSuspension`, the JAR index feature, the
  `java.io.File` canonical-path cache.
- The `COMPAT` locale provider prints a warning; migrate to CLDR.
- Agents attached at run time print a warning (JEP 451).
- Coming from Java 17 (the previous LTS): also pick up text blocks, records, sealed classes,
  `instanceof` patterns (all standard since 16/17), UTF-8 by default (18), and the `Thread`
  changes of 19-20 (`ExecutorService` is `AutoCloseable`, `Thread.getId()` deprecated in favour of
  `threadId()`).
