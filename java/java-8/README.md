# Java 8: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-8.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

**Released:** 18 March 2014 · **LTS:** yes (the first release most teams treat as long-term; still widely deployed)

Java 8 is the biggest language release since generics: lambdas, method references, default
methods and the Stream API changed how everyday Java is written, and `java.time` finally replaced
`Date`/`Calendar`. Every feature below has a package under
`src/main/java/com/tutorials/java8/<package>` with a runnable `demo`, and tests under `tests/`.

## Features

| Feature | JEP / API | Status | Package | Tests |
|---|---|---|---|---|
| Lambda expressions | JEP 126 | Standard | `lambdas` (`LambdaExample`) | `LambdasTest`, golden `lambdas` |
| Effectively final captures | JEP 126 | Standard | `lambdas` (`EffectivelyFinalExample`) | `LambdasTest`, golden `effectively-final` |
| `java.util.function` interfaces | JEP 109 | Standard | `functionalinterfaces` | `FunctionalInterfacesTest` |
| Method and constructor references | JEP 126 | Standard | `methodreferences` | `MethodReferencesTest` |
| Default and static interface methods | JEP 126 | Standard | `interfacemethods` | `InterfaceMethodsTest` |
| Stream API | JEP 107 | Standard | `streams` (`StreamsExample`) | `StreamsTest`, `BehaviourRegressionTest` |
| Primitive streams (`IntStream`...) | JEP 107 | Standard | `streams` (`PrimitiveStreamsExample`) | `StreamsTest` |
| Parallel streams | JEP 107 | Standard | `streams` (`ParallelStreamsExample`) | `StreamsTest` |
| `Collectors` | JEP 107 | Standard | `collectors` | `CollectorsTest`, `OrderReportIntegrationTest` |
| `Optional` | JEP 109 | Standard | `optional` | `OptionalTest` |
| Date & Time API (`java.time`) | JEP 150 | Standard | `datetime` | `DateTimeTest`, `OrderReportIntegrationTest` |
| `CompletableFuture` | JEP 155 | Standard | `completablefuture` | `CompletableFutureTest`, `AsyncWordCountIntegrationTest` |
| Map / Collection default methods | JEP 109 | Standard | `collections` | `CollectionDefaultMethodsTest` |
| `String.join`, `StringJoiner` | JEP 109 | Standard | `strings` | `StringsAndBase64Test` |
| `java.util.Base64` | JEP 135 | Standard | `base64` | `StringsAndBase64Test` |
| Repeating annotations | JEP 120 | Standard | `annotations` (`RepeatingAnnotationsExample`) | `AnnotationsTest`, `AnnotationValidatorIntegrationTest` |
| Type annotations | JEP 104 | Standard | `annotations` (`TypeAnnotationsExample`) | `AnnotationsTest` |
| Parameter names at runtime (`-parameters`) | JEP 118 | Standard | `parameternames` | `AnnotationsTest`, `AnnotationValidatorIntegrationTest` |
| Generalized target-type inference | JEP 101 | Standard | `typeinference` | `TypeInferenceTest` |
| `LongAdder`, `StampedLock`, CHM lambdas | JEP 155 | Standard | `concurrency` | `ConcurrencyTest` |
| `Arrays.parallelSort` / `parallelPrefix` | JEP 103 | Standard | `arrays` | `ArraysAndComparatorsTest` |
| Comparator combinators | JEP 109 | Standard | `comparators` | `ArraysAndComparatorsTest` |
| Exact and unsigned arithmetic | `Math.*Exact`, `Integer.*Unsigned` | Standard | `numbers` | `NumbersAndLocaleTest` |
| `Files.lines/list/walk/find` | JEP 109 | Standard | `nio` | `FilesStreamsTest` |
| BCP 47 locale matching | JEP 128 | Standard | `localematching` | `NumbersAndLocaleTest` |
| Security: SHA-224, PBKDF2-SHA256, `getInstanceStrong`, GCM | JEPs 130, 121, 123, 115 | Standard | `security` | `NashornAndJvmTest` |
| Nashorn JavaScript engine | JEP 174 | Standard in 8 (deprecated 11, removed 15) | `nashorn` | `NashornAndJvmTest` (runs only if the engine exists) |
| PermGen removed, Metaspace added | JEP 122 | JVM / tooling | `jvm` | `NashornAndJvmTest`, `JvmFlagsIntegrationTest` |
| Compact profiles, `jdeps`, JavaFX launcher, HashMap tree bins, DocLint, JDBC 4.2 | JEPs 161, 153, 180, 172, 170 | JVM / tooling, no code | README only | none |

Test counts (JDK 8, `make test`): unit 113, integration 12, regression 77.

---

## Lambda expressions (JEP 126)

**What:** an anonymous function `(params) -> body` that implements a functional interface (one
abstract method). **Problem solved:** anonymous inner classes needed five lines of ceremony per
line of logic, which made callback-style APIs unbearable.

```java
names.sort((a, b) -> Integer.compare(a.length(), b.length()));
Supplier<String> s = () -> "hello";
Function<String, String> f = s -> { String t = s.trim(); return t.toUpperCase(); };
```

**When to use:** any time you pass behaviour: comparators, callbacks, stream operations, `Runnable`s.
**Common mistakes:** expecting `this` to mean the lambda (it is the enclosing object); writing
long multi-statement lambdas (extract a method and use a method reference); checked exceptions
(the `java.util.function` interfaces do not declare any).

## Effectively final captures

A lambda may read a local variable only if it is never reassigned ("effectively final"). The
lambda gets a *copy*; reassignment would make copy and variable disagree. Fix with a fresh local
per loop iteration, an `AtomicInteger` holder, or better, a stream with no mutation.

```java
int snapshot = i;                         // fresh local each iteration
suppliers.add(() -> snapshot * 10);
// int count = 0; list.forEach(x -> count++);   // does not compile
```

## `java.util.function` (JEP 109)

43 standard functional interfaces. Learn the four shapes: `Function<T,R>`, `Predicate<T>`,
`Supplier<T>`, `Consumer<T>`; then the `Bi`, `Unary`/`Binary` and primitive (`IntPredicate`...) variants.
They compose: `f.andThen(g)`, `f.compose(g)`, `p.and(q).or(r).negate()`.

```java
Predicate<String> p = nonEmpty.and(startsWithJ.or(endsWithA)).and(Predicate.isEqual("Jakarta").negate());
```

**Common mistakes:** confusing `andThen` (this first) and `compose` (argument first); boxing in
hot loops (use `IntPredicate`, `ToIntFunction`). Mark your own interfaces `@FunctionalInterface`.

## Method and constructor references (JEP 126)

Four kinds: static `Integer::parseInt`, bound `prefix::concat`, unbound `String::toUpperCase`
(first argument becomes the receiver), constructor `ArrayList::new` / `String[]::new`.

```java
words.stream().map(String::toUpperCase).toArray(String[]::new);
```

**When:** when the reference reads better than the lambda. **Mistake:** a reference cannot add
error handling or reorder arguments; keep the lambda then.

## Default and static interface methods (JEP 126)

**Problem solved:** adding a method to a published interface used to break every implementation.
`default` methods have a body; implementations inherit or override them. `static` methods are
utilities on the interface itself (`Comparator.naturalOrder()`).

```java
interface Shape { double area(); default String describe() { return "area " + area(); }
                  static Shape square(double s) { return () -> s * s; } }
```

Conflict rules: (1) a superclass method beats any default, (2) the more specific interface wins,
(3) otherwise override and pick with `English.super.hello()`. **Mistake:** using defaults to add
state-like behaviour; interfaces still have no instance fields.

## Stream API (JEP 107)

Source -> lazy intermediate operations -> one terminal operation.

```java
words.stream().filter(w -> w.length() > 3).map(String::toUpperCase).sorted().collect(Collectors.toList());
```

**Properties:** lazy (nothing runs without a terminal operation), element-by-element,
short-circuiting (`limit`, `findFirst`, `anyMatch` make infinite streams usable), single use.
**Mistakes:** reusing a stream (`IllegalStateException`), modifying the source inside the
pipeline, `peek` for business logic, `reduce` with a wrong identity.

## Primitive streams

`IntStream`, `LongStream`, `DoubleStream` avoid boxing and add `sum`, `average` (an
`OptionalDouble`), `summaryStatistics`, `range`/`rangeClosed`. Convert with `mapToInt`, `boxed`,
`mapToObj`. `String.chars()` gives an `IntStream`. **Mistake:** printing
`IntSummaryStatistics.toString()` in tests: the average is formatted with the default locale.

## Parallel streams

`parallelStream()` splits work over the common `ForkJoinPool`. Correct only with stateless
operations, associative reductions with a true identity, and `collect` instead of shared mutable
state. `forEach` loses order; `forEachOrdered` and `collect(toList())` keep it.

```java
IntStream.rangeClosed(1, n).parallel().mapToLong(i -> (long) i * i).sum();   // fine
IntStream.rangeClosed(1, 4).parallel().reduce(10, Integer::sum);             // wrong: 10 added per chunk
```

**When:** large data, CPU-bound work, well-splitting sources; never blocking I/O. Measure.

## Collectors

`toList/toSet/toCollection`, `joining`, `groupingBy` (with map factory and downstream
`counting`, `mapping`, `summingDouble`...), `partitioningBy` (always both keys), `toMap` (pass a
merge function or it throws on duplicate keys), `collectingAndThen`, `summarizingDouble`.

```java
sales.stream().collect(groupingBy(Sale::getRegion, TreeMap::new, counting()));
```

**Mistakes:** relying on `HashMap` order from `groupingBy`; `toMap` with duplicate keys; `toMap`
with null values (throws, because it uses `Map.merge`).

## Optional (JEP 109)

A return type for "maybe no result". Use `map`, `flatMap`, `filter`, `orElse`, `orElseGet`,
`orElseThrow(Supplier)`, `ifPresent`.

```java
findUser(id).flatMap(User::getNickname).map(String::toUpperCase).orElse("(no nickname)");
```

**Mistakes:** `Optional.of(null)` (use `ofNullable`); `get()` without a check; `orElse(expensive())`
(always evaluated: use `orElseGet`); Optional fields or parameters (it is not `Serializable`).

## Date & Time API (JEP 150)

Immutable, thread-safe types, each for one concept: `Instant`, `LocalDate/Time/DateTime`,
`ZonedDateTime`/`OffsetDateTime`, `Duration` (time-based) vs `Period` (date-based),
`DateTimeFormatter`, `Clock`.

```java
LocalDate today = LocalDate.now(clock);                    // inject Clock.fixed(...) in tests
date.with(TemporalAdjusters.next(DayOfWeek.FRIDAY));
zdt.plus(Period.ofDays(1)) vs zdt.plus(Duration.ofHours(24))   // differ across a DST change
```

**Mistakes:** calling `now()` without a `Clock` (untestable); using `yyyy` with a STRICT resolver
(year-of-era needs an era; use `uuuu`); formatting month names without an explicit `Locale`.

## CompletableFuture (JEP 155)

A composable future: `supplyAsync`, `thenApply` (map), `thenCompose` (flatMap), `thenCombine`,
`allOf`, `exceptionally`, `handle`.

```java
price.thenCombine(tax, (p, t) -> p + p * t / 100).join();
```

**Mistakes:** running blocking I/O on the default common pool (pass an `Executor`); forgetting that
`join()` throws `CompletionException` and `get()` throws `ExecutionException`, each wrapping the
real cause; never shutting your executor down.

## Map and Collection default methods (JEP 109)

`getOrDefault`, `putIfAbsent`, `computeIfAbsent`, `computeIfPresent`, `compute`, `merge`,
`forEach`, `replaceAll`, `remove(k, v)`, `replace(k, old, new)`; `Collection.removeIf`,
`List.replaceAll`, `List.sort`, `Iterator.forEachRemaining`.

```java
index.computeIfAbsent(key, k -> new ArrayList<>()).add(value);
counts.merge(word, 1, Integer::sum);
```

**Mistakes:** a remapping function that returns `null` *removes* the entry; `merge` on an absent key
stores the given value without calling the function (so "take one from stock" written with `merge`
alone puts 1 in stock; `computeIfPresent` does nothing for an absent key); `removeIf` on
`Arrays.asList` throws `UnsupportedOperationException` as soon as an element matches.

## String.join and StringJoiner

`String.join(", ", parts)`, `new StringJoiner(", ", "[", "]")` with `setEmptyValue` and `merge`,
and `Collectors.joining`. Null elements print as `"null"`.

## Base64 (JEP 135)

`Base64.getEncoder()` (RFC 4648), `getUrlEncoder()` (`-`/`_`, for URLs and tokens),
`getMimeEncoder()` (76-character CRLF lines), `withoutPadding()`.

```java
Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
```

**Mistakes:** decoding MIME text with the basic decoder (rejects line breaks); forgetting the
charset when turning text into bytes; still using `sun.misc.BASE64Encoder`.

## Repeating annotations (JEP 120)

Mark the annotation `@Repeatable(Container.class)` and declare the container. Read with
`getAnnotationsByType`, because `getAnnotation` returns `null` when the annotation is repeated
(the class file stores the container).

## Type annotations (JEP 104)

`@Target(ElementType.TYPE_USE)` lets annotations go wherever a type is used:
`Map<@NonNull K, @NonEmpty String>`, casts, `throws`, `new`. The JDK only stores them; checkers
such as the Checker Framework use them. With RUNTIME retention, read them through
`AnnotatedType` (`getAnnotatedReturnType`, `AnnotatedParameterizedType`...).

## Parameter names at runtime (JEP 118)

`Method.getParameters()` returns `Parameter`s; with `javac -parameters` their real names are kept
(`isNamePresent()`), otherwise `arg0, arg1`. Frameworks (Spring MVC, Jackson) rely on it. This
module's `pom.xml` enables `-parameters`.

## Generalized target-type inference (JEP 101)

Generic methods now infer type arguments from the method-argument position and through nested
calls: `countNames(Collections.emptyList())` compiles. Limit: inference does not flow back through
a chained call, so `Comparator.comparing((String w) -> w.length()).reversed()` needs the explicit
type.

## Concurrency updates (JEP 155)

`LongAdder`/`LongAccumulator` (fast contended counters), `StampedLock` (optimistic reads; not
reentrant), `ConcurrentHashMap` lambda methods plus `newKeySet()` and bulk `reduce`,
`AtomicInteger.updateAndGet/accumulateAndGet`, `ThreadLocal.withInitial`.

```java
long stamp = lock.tryOptimisticRead(); double x = this.x; if (!lock.validate(stamp)) { /* re-read under readLock */ }
```

## Parallel array operations (JEP 103)

`Arrays.parallelSort`, `parallelPrefix` (running totals with an associative operator),
`setAll`/`parallelSetAll`, `Arrays.stream(array, from, to)`.

## Comparator combinators

`Comparator.comparing(key, keyComparator)`, `comparingInt`, `thenComparing`, `reversed`,
`nullsFirst/Last`, `naturalOrder/reverseOrder`, `Map.Entry.comparingByValue`.
**Mistakes:** `(a, b) -> a - b` overflows; `reversed()` flips the whole chain built so far.

## Exact and unsigned arithmetic

`Math.addExact/multiplyExact/toIntExact` throw `ArithmeticException` on overflow;
`Math.floorDiv/floorMod` round towards negative infinity (`floorMod(-1, 7) == 6`);
`Integer.toUnsignedString/parseUnsignedInt/compareUnsigned/divideUnsigned`.

## Files.lines / list / walk / find

Lazy, stream-returning file APIs; `UncheckedIOException` for I/O errors inside lambdas; UTF-8 by
default for `Files.lines`/`newBufferedReader`/`readAllLines` without a charset.
**Mistakes:** not closing the stream (it holds a file handle; use try-with-resources); assuming
`Files.walk` order.

## BCP 47 locale matching (JEP 128)

`Locale.LanguageRange.parse("fr-CH,fr;q=0.9,en;q=0.8")`, then `Locale.filter` (all matches) or
`Locale.lookup` (single best with fallback) against the locales you support. The fallback only
shortens the request, `fr-CH` to `fr`: if you support `fr-FR` but not plain `fr`, `lookup` returns
`null` for that header while `filter` finds `fr-FR`.

## Security additions (JEPs 115, 121, 123, 130)

SHA-224 digests, `PBKDF2WithHmacSHA256`, `SecureRandom.getInstanceStrong()` (may block: do not
call it on hot paths), AES/GCM cipher suites. The lesson uses fixed inputs as test vectors.

## Nashorn (JEP 174; deprecated in 11, removed in 15)

`new ScriptEngineManager().getEngineByName("nashorn")`, `eval`, bindings, `Invocable.getInterface`.
Do not start new work on it: on Java 15+ the engine is gone (use GraalJS or the standalone
`nashorn-core`). The tests skip themselves when the engine is missing.

## JVM / tooling (no new API)

* **PermGen removed, Metaspace added (JEP 122):** class metadata lives in native memory; tune
  with `-XX:MaxMetaspaceSize`. `-XX:PermSize`/`MaxPermSize` are ignored with a warning. Checked for
  real by `MetaspaceExample` (memory pool beans) and `JvmFlagsIntegrationTest` (child JVM).
* **JVM / tooling, no code:** compact profiles `compact1-3` (JEP 161), the `jdeps` dependency
  analyser, launching JavaFX apps with `java` (JEP 153), HashMap tree bins for colliding keys
  (JEP 180), DocLint in javadoc (JEP 172), JDBC 4.2 (`java.time` types in JDBC, JEP 170),
  retired GC combinations (JEP 173), TLS SNI (JEP 114), stronger keystores (JEP 166).

---

## How to run

* JDK: the version in `.java-version` (8). Example:
  `JAVA_HOME=/usr/lib/jvm/java-8-openjdk-amd64 make test`
* `make test-unit`, `make test-integration`, `make test-regression`, `make test` (all three),
  `make golden` (rewrite `tests/regression/golden/*.txt`, then review the diff), `make clean`.
* One demo: `mvn -q compile && java -cp target/classes com.tutorials.java8.streams.StreamsExample`

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/`. From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java8.lambdas.LambdaExample   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make (this version needs no JVM flags: the pom gives the test JVM none):

```bash
mvn -q compile && java -cp target/classes com.tutorials.java8.lambdas.LambdaExample
```

### Main class per feature

| Feature | Main class |
|---|---|
| Repeating annotations | `com.tutorials.java8.annotations.RepeatingAnnotationsExample` |
| Type annotations | `com.tutorials.java8.annotations.TypeAnnotationsExample` |
| `Arrays.parallelSort` / `parallelPrefix` | `com.tutorials.java8.arrays.ParallelArraysExample` |
| `java.util.Base64` | `com.tutorials.java8.base64.Base64Example` |
| Map / Collection default methods | `com.tutorials.java8.collections.CollectionDefaultMethodsExample` |
| `Collectors` | `com.tutorials.java8.collectors.CollectorsExample` |
| Comparator combinators | `com.tutorials.java8.comparators.ComparatorExample` |
| `CompletableFuture` | `com.tutorials.java8.completablefuture.CompletableFutureExample` |
| `LongAdder`, `StampedLock`, CHM lambdas | `com.tutorials.java8.concurrency.ConcurrencyUpdatesExample` |
| Date & Time API (`java.time`) | `com.tutorials.java8.datetime.DateTimeExample` |
| `java.util.function` interfaces | `com.tutorials.java8.functionalinterfaces.FunctionalInterfacesExample` |
| Default and static interface methods | `com.tutorials.java8.interfacemethods.InterfaceMethodsExample` |
| PermGen removed, Metaspace added | `com.tutorials.java8.jvm.MetaspaceExample` |
| Effectively final captures | `com.tutorials.java8.lambdas.EffectivelyFinalExample` |
| Lambda expressions | `com.tutorials.java8.lambdas.LambdaExample` |
| BCP 47 locale matching | `com.tutorials.java8.localematching.LocaleMatchingExample` |
| Method and constructor references | `com.tutorials.java8.methodreferences.MethodReferencesExample` |
| Nashorn JavaScript engine | `com.tutorials.java8.nashorn.NashornExample` |
| `Files.lines/list/walk/find` | `com.tutorials.java8.nio.FilesStreamsExample` |
| Exact and unsigned arithmetic | `com.tutorials.java8.numbers.ExactArithmeticExample` |
| `Optional` | `com.tutorials.java8.optional.OptionalExample` |
| Parameter names at runtime (`-parameters`) | `com.tutorials.java8.parameternames.ParameterNamesExample` |
| Security: SHA-224, PBKDF2-SHA256, `getInstanceStrong`, GCM | `com.tutorials.java8.security.SecurityAdditionsExample` |
| Parallel streams | `com.tutorials.java8.streams.ParallelStreamsExample` |
| Primitive streams (`IntStream`...) | `com.tutorials.java8.streams.PrimitiveStreamsExample` |
| Stream API | `com.tutorials.java8.streams.StreamsExample` |
| `String.join`, `StringJoiner` | `com.tutorials.java8.strings.StringJoinExample` |
| Generalized target-type inference | `com.tutorials.java8.typeinference.TargetTypeInferenceExample` |

## Upgrading from Java 7

* Source compatible in almost all code. New keywords: none. `default` is now also a method modifier.
* Interfaces gaining default methods (`Iterable.forEach`, `Collection.removeIf`, `Map.merge`...)
  can clash with methods of the same name in your own implementations: your class method wins,
  but a different return type is a compile error.
* PermGen flags are ignored: move tuning to `-XX:MaxMetaspaceSize`.
* `java.util.Date`/`Calendar` still work; add `toInstant()`/`Date.from()` bridges and migrate
  gradually to `java.time`. JDBC 4.2 drivers accept `LocalDate`/`LocalDateTime` directly.
* `javadoc` runs DocLint by default and fails on malformed HTML in comments; fix the comments or
  pass `-Xdoclint:none`.
* `HashMap` iteration order changed: Java 8 spreads hash codes differently and adds a colliding key
  at the end of its bucket instead of the front. Never depend on HashMap order.
* `sun.misc.BASE64Encoder` and other internal APIs still work but are now replaceable
  (`java.util.Base64`); `jdeps -jdkinternals` finds remaining uses.

Java 8 has no preview features.
