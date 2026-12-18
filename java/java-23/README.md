# Java 23: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-23.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

Java 23 was released on **17 September 2024**. It is a **non-LTS** (six-month) release between the
Java 21 and Java 25 LTS releases. Its standard additions are **Markdown documentation comments**,
**generational ZGC by default**, the **deprecation of `sun.misc.Unsafe` memory access**, and a
handful of library changes (strict `NumberFormat` parsing, `Instant.until(Instant)`, the random
algorithms moving into `java.base`). Most of the release is previews: **primitive types in
patterns** and **module imports** appear for the first time, while gatherers, the Class-File API,
flexible constructor bodies, implicit classes, structured concurrency and scoped values continue
their preview. **String templates**, previewed in 21 and 22, were **withdrawn** and are not in 23.

Standard examples live in `src/main/java/com/tutorials/java23/<feature>/`; preview examples live in
`src/main/java/com/tutorials/java23/preview/<feature>/` so they are easy to tell apart. Every
example has a deterministic `demo(PrintStream)` and a `main`, and every preview demo prints a
`[PREVIEW in Java 23, JEP nnn]` marker.

## Features

| Feature | JEP / API | Status in 23 | Package | Tests |
|---|---|---|---|---|
| Markdown documentation comments | JEP 467 | Standard (javadoc/javac) | `markdowndoc` + `samples/markdowndoc` | `MarkdownDocExampleTest`, `MarkdownJavadocIntegrationTest` |
| ZGC: generational mode by default | JEP 474 | JVM | `generationalzgcdefault` | `GenerationalZgcDefaultExampleTest`, `JvmOptionsIntegrationTest` |
| Deprecate the memory-access methods in `sun.misc.Unsafe` for removal | JEP 471 | Standard (deprecation + launcher option) | `unsafedeprecation` | `UnsafeDeprecationExampleTest`, `JvmOptionsIntegrationTest`, `MemoryMigrationIntegrationTest`, `BehaviourRegressionTest` |
| `NumberFormat.setStrict`, `Instant.until(Instant)`, random algorithms in `java.base`, `RandomGeneratorFactory.create(seed)` throws when unseedable | API | Standard | `coreapis` | `CoreApisExampleTest`, `BehaviourRegressionTest` |
| Vector API | JEP 469 | **Incubator** (8th) | `vectorapi` | `VectorApiExampleTest`, `MemoryMigrationIntegrationTest` |
| Primitive types in patterns, `instanceof` and `switch` | JEP 455 | **Preview** (1st) | `preview.primitivepatterns` | `PrimitivePatternsPreviewTest`, `SensorReportPreviewIntegrationTest`, `PreviewBehaviourRegressionTest` |
| Module import declarations | JEP 476 | **Preview** (1st) | `preview.moduleimports` | `ModuleImportsPreviewTest` |
| Stream gatherers | JEP 473 | **Preview** (2nd) | `preview.gatherers` | `GatherersPreviewTest`, `SensorReportPreviewIntegrationTest`, `PreviewBehaviourRegressionTest` |
| Class-File API | JEP 466 | **Preview** (2nd) | `preview.classfile` | `ClassFilePreviewTest`, `PreviewBehaviourRegressionTest` |
| Flexible constructor bodies | JEP 482 | **Preview** (2nd) | `preview.flexibleconstructors` | `FlexibleConstructorsPreviewTest` |
| Implicitly declared classes and instance main methods | JEP 477 | **Preview** (3rd) | `preview.implicitclasses` + `samples/implicitclasses` | `ImplicitClassesPreviewTest`, `ImplicitClassLaunchPreviewTest` |
| Structured concurrency | JEP 480 | **Preview** (3rd) | `preview.structuredconcurrency` | `StructuredConcurrencyPreviewTest`, `SensorReportPreviewIntegrationTest` |
| Scoped values | JEP 481 | **Preview** (3rd) | `preview.scopedvalues` | `ScopedValuesPreviewTest`, `SensorReportPreviewIntegrationTest`, `PreviewBehaviourRegressionTest` |
| String templates | (JEP 465 withdrawn) | **Removed** | (none) | (none) |
| Removal of `Thread.suspend/resume`, `ThreadGroup.stop/suspend/resume` | API | Removed | (none) | `BehaviourRegressionTest` |

Every demo's output is pinned in `tests/regression/golden/*.txt` (`GoldenOutputTest` for the
standard demos, `PreviewGoldenOutputTest` for the preview ones).

## Markdown documentation comments (JEP 467, standard)

Write Javadoc in Markdown, in comments that start with `///`, instead of HTML inside `/** */`.

```java
/// Returns the area of this circle, **π r²**.
///
/// - uses [Math#PI]
/// - never negative
///
/// @return the area
public double area() { ... }
```

- **Problem solved:** HTML in comments (`<p>`, `<ul><li>`, `{@code}`) is hard to read in the
  source, which is where most people read docs. Markdown is what developers write everywhere else.
- **What works:** paragraphs, lists, emphasis, `code`, fenced code blocks, GitHub-style tables,
  reference links (`[String#strip()]` links like `{@link}`) and all block tags (`@param`, `@return`,
  `@throws`, `@author`...).
- **When to use:** new code; existing `/** */` comments keep working and both styles can be mixed
  in one file (not for the same element).
- **Mistakes:** a `///` comment must be directly before the declaration. One placed after an
  annotation, or followed by another doc comment, documents nothing. javac's new
  `-Xlint:dangling-doc-comments` reports exactly that (see `MarkdownJavadocIntegrationTest`).

`MarkdownDocExample` itself is documented in Markdown; `MarkdownJavadocIntegrationTest` runs the
real `javadoc` tool (via `ToolProvider.getSystemDocumentationTool()`) on `samples/markdowndoc` and
checks the generated HTML.

## ZGC: generational mode by default (JEP 474, JVM)

`-XX:+UseZGC` now selects **generational** ZGC; the old single-generation mode needs
`-XX:+UseZGC -XX:-ZGenerational`, which is deprecated and prints a warning (it was removed in 24).

- **Problem solved:** most objects die young; collecting young objects often and cheaply lowers
  memory and CPU overhead while keeping ZGC's sub-millisecond pauses.
- **How to check:** generational ZGC registers `ZGC Minor Cycles`/`ZGC Major Cycles` MXBeans,
  non-generational only `ZGC Cycles`. `JvmOptionsIntegrationTest` starts a child JVM with
  `-XX:+UseZGC` and checks the names.
- **When to use:** ZGC is for large heaps and latency-sensitive services; G1 stays the default
  collector when no flag is given.

## Deprecate `sun.misc.Unsafe` memory access (JEP 471)

`getInt`, `putLong`, `compareAndSwapInt`, `allocateMemory`, `freeMemory`, ... are now
`@Deprecated(forRemoval = true, since = "23")`. A new launcher option shows or blocks remaining uses:

```text
--sun-misc-unsafe-memory-access=allow   default in 23: works silently
--sun-misc-unsafe-memory-access=warn    works, prints one warning naming the method and caller
--sun-misc-unsafe-memory-access=debug   like warn, with a stack trace for every use
--sun-misc-unsafe-memory-access=deny    the methods throw UnsupportedOperationException
```

Replacements, both shown in `UnsafeDeprecationExample`:

```java
// on-heap: VarHandle instead of compareAndSwapInt(obj, offset, ...)
COUNTER.getAndAdd(holder, 1);
// off-heap: FFM instead of allocateMemory/putLong/freeMemory
try (Arena arena = Arena.ofConfined()) {
    MemorySegment memory = arena.allocate(ValueLayout.JAVA_LONG, n);
    memory.setAtIndex(ValueLayout.JAVA_LONG, i, value);   // bounds-checked
}                                                          // freed here
```

- **Mistake:** waiting for the removal. Run your tests once with `=warn` (the default from Java 24)
  to find libraries that still use these methods. `JvmOptionsIntegrationTest` runs a real
  `allocateMemory` call under `allow`, `warn` and `deny`.

## Smaller API changes

```java
start.until(end);                                  // Instant.until(Instant) -> Duration
NumberFormat f = NumberFormat.getIntegerInstance(Locale.US);
f.setStrict(true);                                 // "1,234abc" and "12,34" now throw ParseException
RandomGeneratorFactory.of("SecureRandom").create(42L); // UnsupportedOperationException since 23
```

- `NumberFormat`/`DecimalFormat`/`CompactNumberFormat`: `setStrict`/`isStrict`. The default stays
  lenient (parse as much as possible and stop), so strict parsing is opt-in.
- The `jdk.random` module was merged into `java.base`: all `RandomGenerator` algorithms are
  available even in a minimal `jlink` image.
- `RandomGeneratorFactory.create(long)` / `create(byte[])` throw instead of silently ignoring the
  seed for algorithms that cannot be seeded.
- `java.io.Console` got `Locale` overloads of `format`, `printf`, `readLine`, `readPassword` (need a
  terminal, so not demonstrated).

## Vector API (JEP 469, eighth incubator)

Unchanged in substance: SIMD loops with `IntVector`/`FloatVector`, `SPECIES_PREFERRED`, a vector
main loop plus a scalar tail. Needs `--add-modules jdk.incubator.vector` at compile and run time.
It stays incubating until Valhalla's value classes are available.

## Previews in this release

All need **exactly JDK 23** and `--enable-preview` (the pom and Makefile pass it). Each preview
lives in its own package under `preview/`.

### Primitive types in patterns, `instanceof` and `switch` (JEP 455, first preview)

```java
if (value instanceof byte b) { ... }        // only if the int fits in a byte exactly
switch (id) {                                // switch on long
    case 0L -> "zero";
    case long x when x < 0 -> "negative";
    case long x -> "user " + x;
}
switch (flag) { case true -> "on"; case false -> "off"; }   // exhaustive, no default
case Reading(int whole) -> ...               // matches Reading(20.0), not Reading(20.5)
```

The test is **exactness**: a primitive pattern matches only if converting back gives the same
value. `16_777_217 instanceof float` is false (float has 24 bits of precision), `-0.0 instanceof
int` is false (the sign would be lost). Common mistake: thinking of it as a cast, which truncates.

### Module import declarations (JEP 476, first preview)

```java
import module java.base;   // every public type of every package java.base exports
import module java.sql;    // also brings java.xml (required transitively)
import java.sql.Date;      // resolves the java.util.Date / java.sql.Date clash
import java.time.Duration; // resolves java.time.Duration vs javax.xml.datatype.Duration
```

Works in ordinary class-path code. Mistake: ambiguous simple names; a single-type import always
wins, as `ModuleImportsExample` shows for both clashes.

### Stream gatherers (JEP 473, second preview)

Same API as Java 22: `stream.gather(Gatherer)` with built-ins `windowFixed`, `windowSliding`,
`fold`, `scan`, `mapConcurrent`, and custom gatherers from `Gatherer.of`/`ofSequential`
(initializer, integrator, combiner, finisher). The example adds a batching gatherer with a
finisher. Final in Java 24.

### Class-File API (JEP 466, second preview)

`ClassFile.of().build(...)`, `parse(...)`, `transform(model, ClassTransform)`, `verify(...)`. The
23 revision streamlined `CodeBuilder` (`loadConstant` replaces `constantInstruction`, among other
renames). Java 24 renamed `transform` to `transformClass` when it became final.

### Flexible constructor bodies (JEP 482, second preview)

Statements before `super(...)`/`this(...)` (the 22 preview) **plus** assignment to the class's own
fields in that prologue, so a superclass constructor that calls an overridable method sees the
subclass field already set (`"[button OK]"` instead of `"[button null]"`). Reading fields or calling
instance methods before `super(...)` is still an error.

### Implicitly declared classes and instance main methods (JEP 477, third preview)

New in 23: an implicitly declared class automatically imports the static methods of the new
`java.io.IO` (`println`, `print`, `readln`) and the whole `java.base` module, so

```java
void main() {
    println("Hello, " + List.of("Ada", "Duke"));
}
```

is a complete program (`samples/implicitclasses/Greetings.java`, launched by
`ImplicitClassLaunchPreviewTest` with `java --enable-preview --source 23`). `java.io.IO` writes to
`System.console()`; Java 25 moved it to `java.lang.IO` on top of `System.out`.

### Structured concurrency (JEP 480, third preview)

Unchanged from 21/22: `StructuredTaskScope.ShutdownOnFailure` ("all must succeed"),
`ShutdownOnSuccess` ("first wins"), `fork` returns a `Subtask`. The example also writes a custom
policy by overriding `handleComplete` (`CollectingScope`: keep successes, ignore failures). Java 25
replaced the API with `StructuredTaskScope.open(Joiner)`.

### Scoped values (JEP 481, third preview)

Change in 23: `call` takes a `ScopedValue.CallableOp<T, X extends Throwable>` instead of a
`Callable`, so the compiler infers the exact checked exception:

```java
String s = ScopedValue.where(USER, "bob").call(() -> USER.get()); // no try/catch needed now
String c = ScopedValue.where(USER, "bob").call(Config::load);     // throws only IOException
```

`getWhere` and `Carrier.get(Supplier)` were removed. Final in Java 25.

### String templates: withdrawn

String templates (`STR."Hello \{name}"`) were previewed in 21 (JEP 430) and 22 (JEP 459). A third
preview (JEP 465) was planned, but the design was withdrawn and **Java 23 has no string templates**:
code using them does not compile, with or without `--enable-preview`. Use `String.format`,
`formatted(...)` or `MessageFormat` instead; a redesigned feature may come back in a later release.

## How to run

Use the JDK named in `.java-version` (23):

```bash
export JAVA_HOME=/path/to/jdk-23
make test               # unit + integration + regression
make test-unit          # one test class per feature
make test-integration   # child JVMs, javadoc/javac via ToolProvider, the source launcher
make test-regression    # golden demo output + behaviour pins
make golden             # rewrite the golden files, then review the diff
make run DEMO=com.tutorials.java23.preview.primitivepatterns.PrimitivePatternsExample
```

By hand after `mvn -q compile`:

```bash
java --enable-preview --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
     -cp target/classes com.tutorials.java23.coreapis.CoreApisExample
```

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/`. From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java23.markdowndoc.MarkdownDocExample   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make, with the JVM flags the test JVM gets from `pom.xml` (the Makefile's `JAVA_FLAGS`):

```bash
mvn -q compile && java --enable-preview --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
     -cp target/classes com.tutorials.java23.markdowndoc.MarkdownDocExample
```

### Main class per feature

| Feature | Main class |
|---|---|
| Smaller API changes (`NumberFormat.setStrict`, `Instant.until`, ...) | `com.tutorials.java23.coreapis.CoreApisExample` |
| ZGC: generational mode by default | `com.tutorials.java23.generationalzgcdefault.GenerationalZgcDefaultExample` |
| Markdown documentation comments | `com.tutorials.java23.markdowndoc.MarkdownDocExample` |
| Class-File API | `com.tutorials.java23.preview.classfile.ClassFileExample` |
| Flexible constructor bodies | `com.tutorials.java23.preview.flexibleconstructors.FlexibleConstructorsExample` |
| Stream gatherers | `com.tutorials.java23.preview.gatherers.GatherersExample` |
| Implicitly declared classes and instance main methods | `com.tutorials.java23.preview.implicitclasses.ImplicitClassesExample` |
| Module import declarations | `com.tutorials.java23.preview.moduleimports.ModuleImportsExample` |
| Primitive types in patterns, `instanceof` and `switch` | `com.tutorials.java23.preview.primitivepatterns.PrimitivePatternsExample` |
| Scoped values | `com.tutorials.java23.preview.scopedvalues.ScopedValuesExample` |
| Structured concurrency | `com.tutorials.java23.preview.structuredconcurrency.StructuredConcurrencyExample` |
| Deprecate the memory-access methods in `sun.misc.Unsafe` for removal | `com.tutorials.java23.unsafedeprecation.UnsafeDeprecationExample` |
| Vector API | `com.tutorials.java23.vectorapi.VectorApiExample` |

## Upgrading from Java 22

- **String templates are gone.** Code written for the 21/22 previews must be rewritten.
- **Removed:** `Thread.suspend()`, `Thread.resume()`, `ThreadGroup.suspend()`, `resume()` and
  `stop()` (they had already been degraded to throw `UnsupportedOperationException`). The `jdk.random` module
  no longer exists; remove `requires jdk.random` from module descriptors.
- **Deprecated for removal:** `sun.misc.Unsafe` memory-access methods (JEP 471). Try
  `--sun-misc-unsafe-memory-access=warn`.
- **Behaviour changes:**
  - `-XX:+UseZGC` means generational ZGC; `-XX:-ZGenerational` warns.
  - javac no longer runs annotation processors found on the class path unless asked: pass
    `-proc:full`, `-processor` or `--processor-path` explicitly if your build relied on discovery.
  - `RandomGeneratorFactory.create(seed)` throws `UnsupportedOperationException` for unseedable
    algorithms such as `SecureRandom`.
- **Preview API changes since 22:** scoped values use `CallableOp`; Class-File API renames; flexible
  constructor bodies allow field assignment before `super(...)`; implicit classes import
  `java.io.IO` and `java.base`. Preview code compiled for 22 must be recompiled with `--release 23`.
- Coming from Java 21 (the previous LTS): also see `java/java-22` (FFM API, unnamed variables,
  multi-file source launch).
