# Java 22: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-22.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

Java 22 was released on **19 March 2024**. It is a **non-LTS** (six-month) release between the
Java 21 and Java 25 LTS releases. Its big standard features are the **Foreign Function & Memory
API** (final after three previews), **unnamed variables and patterns**, and **multi-file
source-code launching**; it also brought the first previews of **stream gatherers**, the
**Class-File API** and **statements before `super(...)`**.

Standard examples live in `src/main/java/com/tutorials/java22/<feature>/`; preview examples live
in `src/main/java/com/tutorials/java22/preview/<feature>/` so they are easy to tell apart. Every
example has a deterministic `demo(PrintStream)` and a `main`.

## Features

| Feature | JEP / API | Status in 22 | Package | Tests |
|---|---|---|---|---|
| Unnamed variables and patterns | JEP 456 | Standard | `unnamedvariables` | `UnnamedVariablesExampleTest`, `NativeReportIntegrationTest`, `BehaviourRegressionTest` |
| Foreign Function & Memory API | JEP 454 | Standard | `ffm` | `ForeignFunctionMemoryExampleTest`, `NativeReportIntegrationTest`, `BehaviourRegressionTest` |
| Launch multi-file source-code programs | JEP 458 | Standard (launcher) | `multifilelaunch` + `samples/multifile*` | `MultiFileLaunchExampleTest`, `MultiFileLaunchIntegrationTest` |
| `java.text.ListFormat` | API | Standard | `listformat` | `ListFormatExampleTest`, `NativeReportIntegrationTest` |
| `Class.forPrimitiveName`, `StandardCharsets.UTF_32*`, `RandomGenerator.equiDoubles`, Unicode 15.1, CLDR era names | API | Standard | `coreapis` | `CoreApisExampleTest`, `BehaviourRegressionTest` |
| Vector API | JEP 460 | **Incubator** (7th) | `vectorapi` | `VectorApiExampleTest`, `NativeReportIntegrationTest` |
| Region pinning for G1 | JEP 423 | JVM, no code | (none) | (none) |
| Statements before `super(...)` | JEP 447 | **Preview** (1st) | `preview.statementsbeforesuper` | `StatementsBeforeSuperPreviewTest` |
| Stream gatherers | JEP 461 | **Preview** (1st) | `preview.gatherers` | `GatherersPreviewTest`, `RequestFanOutPreviewIntegrationTest`, `PreviewBehaviourRegressionTest` |
| Class-File API | JEP 457 | **Preview** (1st) | `preview.classfile` | `ClassFilePreviewTest` |
| String templates | JEP 459 | **Preview** (2nd) | `preview.stringtemplates` | `StringTemplatesPreviewTest`, `RequestFanOutPreviewIntegrationTest` |
| Implicitly declared classes and instance main methods | JEP 463 | **Preview** (2nd) | `preview.implicitclasses` + `samples/implicitclasses` | `ImplicitClassesPreviewTest`, `ImplicitClassLaunchPreviewTest` |
| Structured concurrency | JEP 462 | **Preview** (2nd) | `preview.structuredconcurrency` | `StructuredConcurrencyPreviewTest`, `RequestFanOutPreviewIntegrationTest` |
| Scoped values | JEP 464 | **Preview** (2nd) | `preview.scopedvalues` | `ScopedValuesPreviewTest`, `RequestFanOutPreviewIntegrationTest` |

Golden output: `GoldenOutputTest` (standard demos) and `PreviewGoldenOutputTest` (preview demos)
compare every demo with `tests/regression/golden/<name>.txt`.

## Unnamed variables and patterns (JEP 456, standard)

**What it is.** `_` declares a variable or pattern that is never used.

**Problem it solves.** Forced names for ignored things (`catch (Exception ignored)`, loop counters,
record components you do not need) add noise and warnings, and hide what matters.

```java
if (sale instanceof Sale(String product, _, int units, _)) { ... }  // unnamed patterns
case Scroll _, KeyPress _ -> "keyboard or wheel";                   // several patterns, one case
catch (NumberFormatException _) { return fallback; }                 // unnamed catch parameter
map.forEach((key, _) -> keys.add(key));                              // unnamed lambda parameter
for (int i = 0, _ = sideEffect(); i < n; i++) { ... }               // unnamed local
```

**When to use it.** Whenever a name would only say "ignored".

**Common mistakes.** `_` cannot be read (`System.out.println(_)` does not compile). A multi-pattern
`case` is only allowed when no pattern binds a name. Fields and method parameters cannot be `_`.

## Foreign Function & Memory API (JEP 454, standard)

**What it is.** `java.lang.foreign`: `Arena` (lifetime), `MemorySegment` (safe memory region),
`MemoryLayout`/`ValueLayout` (C types and structs), `Linker` (downcalls into C, upcalls from C).

**Problem it solves.** JNI needs C glue code per platform and is error-prone; `ByteBuffer` is
limited to 2 GB and has no deterministic free; `sun.misc.Unsafe` is unsafe and going away.

```java
Linker linker = Linker.nativeLinker();
MethodHandle strlen = linker.downcallHandle(linker.defaultLookup().find("strlen").orElseThrow(),
        FunctionDescriptor.of(JAVA_LONG, ADDRESS));
try (Arena arena = Arena.ofConfined()) {
    long len = (long) strlen.invokeExact(arena.allocateFrom("Hello"));   // 5
}
```

The example also sorts with C's `qsort`, passing a Java comparator as a C function pointer
(`Linker.upcallStub`), and reads/writes a struct through layout `VarHandle`s.

**When to use it.** Calling native libraries, large or memory-mapped off-heap data, interop with
C data structures.

**Common mistakes.**
- Using a segment after its arena is closed (throws `IllegalStateException`) or from another
  thread with a confined arena (`WrongThreadException`).
- Forgetting the base offset coordinate: in the final API `X.get(segment, 0L)` (the Java 21
  preview had `X.get(segment)`).
- Not passing `--enable-native-access=ALL-UNNAMED` (or a module name): restricted methods then
  print a warning, and a future release will refuse them.
- Upcall stubs live only as long as their arena.

## Launch multi-file source-code programs (JEP 458, standard)

**What it is.** `java Main.java` now compiles, on demand and in memory, the other `.java` files
that `Main` uses, found in the source tree rooted at the file's package root.

**Problem it solves.** Single-file launch (Java 11) stopped working the moment a program grew a
second file, forcing an early jump to javac or a build tool.

```bash
java samples/multifile/Main.java Ada                     # Main uses Greeter.java next to it
java samples/multifile-packages/com/example/app/App.java # finds com/example/util/Text.java
```

**When to use it.** Scripts, prototypes, teaching, small tools.

**Common mistakes.** The launched file's folder must match its package; only files that are
actually referenced are compiled; it is not a build system (no dependency resolution beyond
`--class-path`).

## Other new APIs

- **`java.text.ListFormat`** (`listformat`): locale-aware lists: "red, green, and blue" (US),
  "red, green und blue" (German), plus `OR` and `UNIT` types and `parse`. An empty list is rejected.
- **`Class.forPrimitiveName("int")`** returns `int.class` (null for non-primitive names).
- **`StandardCharsets.UTF_32`, `UTF_32BE`, `UTF_32LE`**.
- **`RandomGenerator.equiDoubles(left, right, includeLeft, includeRight)`**: evenly distributed
  doubles in a range with explicit bound inclusion.
- **Unicode 15.1**, e.g. the block `CJK_UNIFIED_IDEOGRAPHS_EXTENSION_I`.
- **`Console.isTerminal()`** tells whether the console is a real terminal (not demonstrated: the
  answer depends on how the program is started).

## Vector API (JEP 460, seventh incubator)

Same API as Java 21's sixth incubator; see `vectorapi`. Needs `--add-modules jdk.incubator.vector`.
`NativeReportIntegrationTest` loads vectors straight from FFM memory with `IntVector.fromMemorySegment`.
It widens the lanes to `long` (`convertShape(VectorOperators.I2L, ...)`) before it adds them, because
`IntVector.reduceLanes(ADD)` adds in `int` and wraps before the result reaches a `long` variable.

## JVM / tooling, no code

- **JEP 423, region pinning for G1.** JNI critical regions (e.g. `GetPrimitiveArrayCritical`)
  no longer stall all garbage collection with G1; only the region holding the array is pinned.
  Nothing to change in Java code; there is no reliable, portable check from Java.

## Previews in this release

Previews must be enabled with `--enable-preview` at compile and run time, and class files only run
on **exactly JDK 22**. That is why this folder pins Java 22 and why the preview examples sit in
their own `preview` packages and `*Preview*Test` classes.

### Statements before `super(...)` (JEP 447)

```java
PositiveBigInteger(long value) {
    if (value <= 0) throw new IllegalArgumentException("not positive: " + value);
    super(Long.toString(value));
}
```

Validate or compute arguments before calling the superclass (or `this(...)`) constructor, as long
as the code does not touch `this`. Java 23 (JEP 482) also allows assigning fields there; final in
Java 25 as "flexible constructor bodies".

### Stream gatherers (JEP 461)

`stream.gather(gatherer)` adds custom intermediate operations. Built-ins:
`Gatherers.windowFixed(3)`, `windowSliding(3)`, `fold`, `scan`, `mapConcurrent`. Custom gatherers
have an initializer (state), an integrator (per element, may stop early) and a finisher.
Mistake to avoid: integrators must respect `downstream.push(...)` returning `false`.

### Class-File API (JEP 457)

`ClassFile.of().build(...)` generates bytecode, `ClassFile.of().parse(bytes)` reads it: a JDK
replacement for ASM that is always up to date with the newest class-file version. The example
generates a `Calculator` class, parses it and loads it.

### String templates (JEP 459, second preview)

Unchanged from Java 21 except an internal typing detail: `STR."\{a} + \{b}"`, `FMT`, `RAW`,
custom processors. **Withdrawn in Java 23**: this code does not compile on any later JDK.

### Implicitly declared classes and instance main methods (JEP 463, second preview)

Renamed from "unnamed classes". New launch protocol: `main(String[])` (static or instance) wins,
then `main()`. `samples/implicitclasses/HelloImplicit.java` is launched by
`ImplicitClassLaunchPreviewTest` with `java --enable-preview --source 22 ...`.

### Structured concurrency (JEP 462) and scoped values (JEP 464), second previews

Unchanged from Java 21: `StructuredTaskScope.ShutdownOnFailure` / `ShutdownOnSuccess` and
`ScopedValue.where(KEY, value).run/call/get`. `RequestFanOutPreviewIntegrationTest` combines them
with a gatherer and a string template.

## How to run

Use the JDK named in `.java-version` (22):

```bash
export JAVA_HOME=/path/to/jdk-22
make test               # unit + integration + regression
make test-unit
make test-integration   # launches the samples with the source launcher of this JDK
make test-regression    # golden demo output + behaviour pins
make golden             # rewrite the golden files, then review the diff
make run DEMO=com.tutorials.java22.ffm.ForeignFunctionMemoryExample
```

By hand after `mvn -q compile`:

```bash
java --enable-preview --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
     -cp target/classes com.tutorials.java22.preview.gatherers.GatherersExample
```

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/`. From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java22.unnamedvariables.UnnamedVariablesExample   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make, with the JVM flags the test JVM gets from `pom.xml` (the Makefile's `JAVA_FLAGS`):

```bash
mvn -q compile && java --enable-preview --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
     -cp target/classes com.tutorials.java22.unnamedvariables.UnnamedVariablesExample
```

### Main class per feature

| Feature | Main class |
|---|---|
| Other new APIs (`Class.forPrimitiveName`, `UTF_32*`, `equiDoubles`, ...) | `com.tutorials.java22.coreapis.CoreApisExample` |
| Foreign Function & Memory API | `com.tutorials.java22.ffm.ForeignFunctionMemoryExample` |
| `java.text.ListFormat` | `com.tutorials.java22.listformat.ListFormatExample` |
| Launch multi-file source-code programs | `com.tutorials.java22.multifilelaunch.MultiFileLaunchExample` |
| Class-File API | `com.tutorials.java22.preview.classfile.ClassFileExample` |
| Stream gatherers | `com.tutorials.java22.preview.gatherers.GatherersExample` |
| Implicitly declared classes and instance main methods | `com.tutorials.java22.preview.implicitclasses.ImplicitClassesExample` |
| Scoped values | `com.tutorials.java22.preview.scopedvalues.ScopedValuesExample` |
| Statements before `super(...)` | `com.tutorials.java22.preview.statementsbeforesuper.StatementsBeforeSuperExample` |
| String templates | `com.tutorials.java22.preview.stringtemplates.StringTemplatesExample` |
| Structured concurrency | `com.tutorials.java22.preview.structuredconcurrency.StructuredConcurrencyExample` |
| Unnamed variables and patterns | `com.tutorials.java22.unnamedvariables.UnnamedVariablesExample` |
| Vector API | `com.tutorials.java22.vectorapi.VectorApiExample` |

## Upgrading from Java 21

- FFM is final with renamed methods: `allocateUtf8String` became `allocateFrom`,
  `getUtf8String` became `getString`, `allocateArray` became `allocateFrom(layout, values...)`, and
  layout var handles gained a base-offset coordinate. Restricted methods warn without
  `--enable-native-access`.
- `_` is now an unnamed variable without `--enable-preview`.
- The Java 21 "unnamed classes" preview code needs `--source 22` and follows the new launch protocol.
- Removed: `Thread.countStackFrames()`, `sun.misc.Unsafe.shouldBeInitialized/ensureClassInitialized`,
  the old core-reflection implementation, `jdeps -profile`.
- Deprecated for removal: `sun.misc.Unsafe` `park`, `unpark`, `getLoadAverage` and the fence methods.
- Behaviour: `System.console()` now returns a `Console` even when output is redirected (check
  `isTerminal()`); era names from CLDR (`Locale.ROOT` prints "CE"/"BCE" instead of "AD"/"BC");
  on Linux `BasicFileAttributes.creationTime()` returns the real birth time; ZIP64 extra fields are
  checked more strictly than in 21.
