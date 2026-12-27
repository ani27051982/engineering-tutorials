# Java 12: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-12.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

> **Released:** 19 March 2019 · **LTS:** no (six-month feature release, superseded by Java 13)
> · **JDK for this folder:** exactly 12 (see `.java-version`; the preview code needs it)

Java 12 is a small release with one big preview: **switch expressions** (JEP 325), the first
language feature to go through the preview process. Around it come handy APIs
(`String.indent/transform`, `Collectors.teeing`, `Files.mismatch`, compact number formatting,
new `CompletableFuture` recovery methods), the JVM Constants API for tool builders, and JVM work:
the Shenandoah collector, default CDS archives and two G1 improvements.

Every feature has a package under `src/main/java/com/tutorials/java12` with a runnable `demo`,
unit tests in `tests/unit` and a golden output in `tests/regression/golden`.

## Features

| Feature | JEP / API | Status | Package | Tests |
|---|---|---|---|---|
| Switch expressions (arrow labels, several labels, `break value`) | JEP 325 | **Preview** (1st preview) | `switchexpressions` | `SwitchExpressionsExampleTest`, `CommandRouterPreviewIntegrationTest`, `PreviewGoldenOutputTest`, `PreviewBehaviourRegressionTest` |
| `String.indent`, `String.transform` | API | Standard | `stringapi` | `StringIndentTransformExampleTest`, `SalesReportIntegrationTest` |
| `Collectors.teeing` | API | Standard | `collectors` | `TeeingExampleTest`, `SalesReportIntegrationTest` |
| `Files.mismatch` | API | Standard | `files` | `FilesMismatchExampleTest`, `SalesReportIntegrationTest` |
| Compact number formatting | API, `NumberFormat.getCompactNumberInstance` | Standard | `compactnumber` | `CompactNumberExampleTest` |
| `exceptionallyAsync`, `exceptionallyCompose`, `exceptionallyComposeAsync` | API, `CompletionStage` | Standard | `completablefuture` | `ExceptionallyExampleTest`, `SalesReportIntegrationTest` |
| JVM Constants API (`ClassDesc`, `MethodTypeDesc`, `Constable`...), `Class.arrayType/componentType/descriptorString` | JEP 334 | Standard | `constants` | `ConstantsApiExampleTest` |
| `InputStream.skipNBytes` | API | Standard | `iostreams` | `SkipNBytesExampleTest` |
| Unicode 11 | JDK data update | Standard | `unicode` | `Unicode11ExampleTest` |
| Shenandoah GC | JEP 189 | JVM / tooling (experimental) | `jvm` | `JvmFeaturesIntegrationTest` |
| Default CDS archives | JEP 341 | JVM / tooling | `jvm` | `JvmFeaturesIntegrationTest` |
| Promptly return unused committed memory from G1 | JEP 346 | JVM / tooling | `jvm` | `JvmFeaturesIntegrationTest` |
| Abortable mixed collections for G1 | JEP 344 | JVM / tooling, no code | – | – |
| Microbenchmark suite (JMH in the JDK sources) | JEP 230 | JVM / tooling, no code | – | – |
| One AArch64 port, not two | JEP 340 | JVM / tooling, no code | – | – |

## Switch expressions (JEP 325, PREVIEW)

**What it is.** Four changes to `switch`: arrow labels (`case X -> ...`) with no fall-through,
several labels per case (`case SATURDAY, SUNDAY ->`), `switch` usable as an expression that must be
exhaustive, and, in Java 12 only, `break value;` to return a value from a block.

**The problem it solves.** The classic switch statement falls through when you forget `break`, and
computing a value means declaring a variable and assigning it in every case.

```java
int letters = switch (day) {
    case MONDAY, FRIDAY, SUNDAY -> 6;
    case TUESDAY -> 7;
    case THURSDAY, SATURDAY -> 8;
    case WEDNESDAY -> 9;              // no default needed: every constant is covered
};

String kind = switch (n) {
    case 0 -> "zero";
    default -> {
        String result = n < 0 ? "negative" : "large";
        break result;                 // Java 12 only; Java 13+ write: yield result;
    }
};
```

**When to use it.** Mapping a value to another value, and any switch where fall-through would be a
bug.

**Common mistakes.**
- Forgetting `--enable-preview` on both javac and java: the class files are marked as preview and
  will not load without it.
- Expecting the Java 12 syntax to survive: `break value` became `yield value` in Java 13
  (JEP 354), so this package compiles on JDK 12 only.
- Mixing `->` and `:` labels in one switch (compile error), or a non-exhaustive switch
  expression over `int`/`String` without `default` (compile error). Both are checked in
  `SwitchExpressionsExampleTest` by compiling snippets.
- `switch` on `null` still throws `NullPointerException`.

## `String.indent` and `String.transform`

**What it is.** `indent(n)` adds or removes leading spaces on every line, normalises line endings
to `\n` and always ends with `\n` (only an empty string stays empty); `transform(f)` returns `f.apply(this)`.

```java
"a\nb".indent(2);                        // "  a\n  b\n"
"    a\n  b".indent(-2);                 // "  a\nb\n"
title.strip().transform(Slug::of);       // keep a fluent chain with your own function
```

**When to use it.** Nesting generated text (reports, YAML, code), normalising line endings;
`transform` when a chain of String calls needs one custom step.

**Common mistakes.** Forgetting that `indent` always adds the final newline (`indent(0)` is not
a no-op) and that a negative indent only removes whitespace.

## `Collectors.teeing`

**What it is.** `teeing(collector1, collector2, merger)` sends every element to two collectors
and merges the two results.

```java
double avg = values.stream().collect(Collectors.teeing(
        Collectors.summingDouble(Integer::doubleValue),
        Collectors.counting(),
        (sum, count) -> count == 0 ? 0 : sum / count));
```

**When to use it.** Two aggregates in one pass: average, min and max, total plus a filtered list.

**Common mistakes.** The merger also runs for an empty stream: handle zero counts and empty
`Optional`s from `minBy`/`maxBy`.

## `Files.mismatch`

**What it is.** The index of the first differing byte between two files, or `-1L` when they are
identical.

```java
if (Files.mismatch(expected, actual) == -1L) { /* identical */ }
```

**Common mistakes.** Testing for `0` instead of `-1` (0 means the first byte differs). For a file
that is a prefix of the other the result is the shorter file's size. Comparison is byte-wise, so
`\n` versus `\r\n` is a difference.

## Compact number formatting

**What it is.** `NumberFormat.getCompactNumberInstance(locale, Style.SHORT|LONG)` formats
1,000 as "1K" / "1 thousand" using CLDR data, and parses such text back.

```java
NumberFormat compact = NumberFormat.getCompactNumberInstance(Locale.US, NumberFormat.Style.SHORT);
compact.format(1_750_000);                 // "2M"
compact.setMaximumFractionDigits(1);
compact.format(1_750_000);                 // "1.8M"
```

**Common mistakes.** Using the default locale (output differs between machines), forgetting
that no fraction digits are shown by default, and sharing one instance between threads (not
thread-safe).

## `CompletableFuture`: `exceptionallyAsync`, `exceptionallyCompose(Async)`

**What it is.** `exceptionallyAsync` recovers with a value on an executor; `exceptionallyCompose`
recovers with another `CompletionStage` (for example a fallback call), flattened for you.

```java
primaryLookup(id).exceptionallyCompose(failure -> fallbackLookup(id));
```

**Common mistakes.** The recovery function usually receives a `CompletionException`; use
`getCause()` for the real error. A failing fallback stage fails the whole chain.

## JVM Constants API (JEP 334)

**What it is.** `java.lang.constant`: nominal descriptors for class-file constants (`ClassDesc`,
`MethodTypeDesc`, `MethodHandleDesc`, `DynamicConstantDesc`), the `Constable` interface
(implemented by `String`, `Integer`, `Class`, `MethodType`, enums...) and `ConstantDescs` with
common descriptors. Also new: `Class.arrayType()`, `componentType()`, `descriptorString()`.

```java
DirectMethodHandleDesc length = MethodHandleDesc.ofMethod(DirectMethodHandleDesc.Kind.VIRTUAL,
        ConstantDescs.CD_String, "length", MethodTypeDesc.of(ConstantDescs.CD_int));
MethodHandle handle = (MethodHandle) length.resolveConstantDesc(MethodHandles.lookup());
```

**When to use it.** Bytecode generators, compilers, annotation processors, `invokedynamic`
bootstraps: describing types without loading them. Ordinary application code rarely needs it.

**Common mistakes.** `ClassDesc.of` takes a binary name (`java.util.Map$Entry` for nested
classes). In the Java 12 API `ClassDesc.resolveConstantDesc` is declared to return `Object`, so
cast the result (later JDKs return `Class<?>`).

## `InputStream.skipNBytes`

Skips exactly n bytes or throws `EOFException`, unlike `skip(n)`, which may skip fewer bytes
silently. Use it when parsing binary formats with fixed-size headers.

## Unicode 11

Character data moves to Unicode 11: Georgian Mtavruli capitals (U+1C90..U+1CBF), new emoji such as
U+1F970 and U+1F9B0. `Character.isDefined`, `getName`, case mapping and regex classes reflect it.

## JVM / tooling

- **Shenandoah (JEP 189, experimental):** `-XX:+UnlockExperimentalVMOptions -XX:+UseShenandoahGC`.
  Concurrent compaction, pause times independent of heap size. Not every vendor's build includes
  it, so `JvmFeaturesIntegrationTest` skips (assumption) when it is missing.
- **Default CDS archives (JEP 341):** `lib/server/classes.jsa` ships with the JDK and is used by
  default, giving faster start-up. `-Xshare:on` fails if it cannot be used, `-Xshare:off` disables it.
- **G1 returns idle memory (JEP 346):** `-XX:G1PeriodicGCInterval=<ms>` triggers periodic
  concurrent cycles when the application is idle, so the heap shrinks and memory goes back to the
  OS (good for containers billed by memory).
- **G1 abortable mixed collections (JEP 344):** automatic; G1 can stop the optional part of a
  mixed collection to meet its pause goal. No flag or code.
- **Microbenchmark suite (JEP 230)** and **one AArch64 port (JEP 340):** JDK build and source-tree
  changes; nothing visible to Java programs.

## How to run

```bash
export JAVA_HOME=/path/to/jdk-12     # exactly 12: the preview code needs it
make test                            # unit + integration + regression
make test-unit
make test-integration
make test-regression
make golden                          # rewrite tests/regression/golden/*.txt

mvn -q compile
java -cp target/classes com.tutorials.java12.collectors.TeeingExample
java --enable-preview -cp target/classes com.tutorials.java12.switchexpressions.SwitchExpressionsExample
```

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/`. From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java12.switchexpressions.SwitchExpressionsExample   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make, with the JVM flags the test JVM gets from `pom.xml` (the Makefile's `JAVA_FLAGS`):

```bash
mvn -q compile && java --enable-preview -cp target/classes \
     com.tutorials.java12.switchexpressions.SwitchExpressionsExample
```

### Main class per feature

| Feature | Main class |
|---|---|
| `Collectors.teeing` | `com.tutorials.java12.collectors.TeeingExample` |
| Compact number formatting | `com.tutorials.java12.compactnumber.CompactNumberExample` |
| `exceptionallyAsync`, `exceptionallyCompose`, `exceptionallyComposeAsync` | `com.tutorials.java12.completablefuture.ExceptionallyExample` |
| JVM Constants API (`ClassDesc`, `MethodTypeDesc`, `Constable`), `Class.arrayType`... | `com.tutorials.java12.constants.ConstantsApiExample` |
| `Files.mismatch` | `com.tutorials.java12.files.FilesMismatchExample` |
| `InputStream.skipNBytes` | `com.tutorials.java12.iostreams.SkipNBytesExample` |
| JVM / tooling (Shenandoah, default CDS archives, G1 memory return) | `com.tutorials.java12.jvm.JvmFeaturesExample` |
| `String.indent`, `String.transform` | `com.tutorials.java12.stringapi.StringIndentTransformExample` |
| Switch expressions (arrow labels, several labels, `break value`) | `com.tutorials.java12.switchexpressions.SwitchExpressionsExample` |
| Unicode 11 | `com.tutorials.java12.unicode.Unicode11Example` |

## Upgrading from Java 11

- No public API that typical applications use was removed. One behaviour change to know: the
  `finalize()` methods of `FileInputStream` and `FileOutputStream` (deprecated for removal since
  Java 9) are gone; their file descriptors are released by a `Cleaner` instead. Always close
  streams with try-with-resources rather than relying on garbage collection.
- The default CDS archive changes start-up behaviour slightly (faster); custom `-Xshare` scripts
  still work.
- Unicode 11 data can change results of `Character` and regex for newly assigned code points.
- Code that used the Java 11 incubator-free APIs keeps working unchanged.

## Previews in this release

- **Switch expressions, JEP 325, 1st preview.** Compiled with `--enable-preview` and
  `--release 12` (see `pom.xml`) and run with `--enable-preview` (surefire `argLine`). Preview
  class files only run on the exact JDK that compiled them, so this folder must be built with
  JDK 12. Java 13 changed the syntax (`yield` instead of `break value`), and Java 14 made switch
  expressions standard.
