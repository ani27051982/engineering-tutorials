# Java 9: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-9.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

**Released:** 21 September 2017 · **LTS:** no (a feature release, superseded by Java 10 in March 2018,
the first release of the six-month cadence)

Java 9 is the release of the **module system** (Project Jigsaw): the JDK itself was split into
about 75 modules and applications can declare their own. Around it came a long list of
smaller, very practical additions: `List.of`/`Map.of`, private interface methods, `jshell`,
`ProcessHandle`, `StackWalker`, `Flow`, `VarHandle`, new `Stream`/`Optional`/`CompletableFuture`
methods and the `--release` compiler flag. Every feature below has a package under
`src/main/java/com/tutorials/java9/<package>` with a runnable `demo`, and tests under `tests/`.
Tools that cannot live in an ordinary class path build (modules, multi-release jars, compiler
rules) are real source trees under `samples/`, compiled and launched by the integration tests.

## Features

| Feature | JEP / API | Status | Package | Tests |
|---|---|---|---|---|
| Module system (JPMS) | JEP 261, 200, 220, 260 | Standard | `modules` + `samples/modules`, `samples/encapsulation-violation` | `RuntimeAndReflectionTest`, `ModulesIntegrationTest`, golden `modules` |
| Private interface methods | JEP 213 | Standard | `interfaceprivatemethods` | `LanguageChangesTest`, `CompilerChecksIntegrationTest` |
| Milling Project Coin (try-with-resources on variables, diamond + anonymous class, `@SafeVarargs` on private methods, `_` keyword) | JEP 213 | Standard | `projectcoin` | `LanguageChangesTest`, `CompilerChecksIntegrationTest` |
| Collection factories `List/Set/Map.of`, `Map.ofEntries` | JEP 269 | Standard | `collectionfactories` | `CollectionFactoriesTest`, `BehaviourRegressionTest` |
| Stream `takeWhile`/`dropWhile`/`iterate`/`ofNullable`, `Collectors.filtering`/`flatMapping` | core-libs API | Standard | `streams` | `StreamAndOptionalAdditionsTest`, `OrderStreamIntegrationTest` |
| Optional `ifPresentOrElse`/`or`/`stream` | core-libs API | Standard | `optional` | `StreamAndOptionalAdditionsTest` |
| Process API (`ProcessHandle`) | JEP 102 | Standard | `processapi` | `RuntimeAndReflectionTest` |
| Reactive Streams `Flow` + `SubmissionPublisher` | JEP 266 | Standard | `flow` | `ConcurrencyAdditionsTest`, `OrderStreamIntegrationTest` |
| CompletableFuture `orTimeout`/`completeOnTimeout`/`delayedExecutor`/`failedFuture`/`copy` | JEP 266 | Standard | `completablefuture` | `ConcurrencyAdditionsTest`, `BehaviourRegressionTest` |
| Variable handles (`VarHandle`) + `Thread.onSpinWait` | JEP 193, JEP 285 | Standard | `varhandles` (`VarHandleExample`) | `ConcurrencyAdditionsTest` |
| Enhanced method handles | JEP 274 | Standard | `varhandles` (`MethodHandlesExample`) | `ConcurrencyAdditionsTest` |
| Stack-Walking API (`StackWalker`) | JEP 259 | Standard | `stackwalker` | `RuntimeAndReflectionTest`, `BehaviourRegressionTest` |
| `Objects.requireNonNullElse(Get)`, `checkIndex`... | core-libs API | Standard | `objects` | `ApiAdditionsTest` |
| `InputStream.transferTo`/`readAllBytes`/`readNBytes` | core-libs API | Standard | `io` | `ApiAdditionsTest`, `BehaviourRegressionTest` |
| `Arrays.equals`(ranges)/`compare`/`mismatch` | core-libs API | Standard | `arrays` | `ApiAdditionsTest` |
| Regex/Scanner: `Matcher.results`, `replaceAll(Function)`, `Scanner.tokens`/`findAll` | core-libs API | Standard | `apiadditions` (`TextAdditionsExample`) | `ApiAdditionsTest` |
| java.time/math: `datesUntil`, `Duration.toXxxPart`, `Math.fma`, `BigInteger.sqrt`, `Enumeration.asIterator` | core-libs API | Standard | `apiadditions` (`TimeAndMathAdditionsExample`) | `ApiAdditionsTest` |
| Enhanced deprecation `@Deprecated(since, forRemoval)` | JEP 277 | Standard | `deprecation` | `RuntimeAndReflectionTest` |
| New version-string scheme, `Runtime.Version` | JEP 223 | Standard | `versionstring` | `RuntimeAndReflectionTest`, `JvmToolingIntegrationTest` |
| JShell (REPL) and its `jdk.jshell` API | JEP 222 | Standard | `jshell` | `PlatformAdditionsTest` |
| UTF-8 property resource bundles | JEP 226 | Standard | `resourcebundles` | `PlatformAdditionsTest` |
| SHA-3, DRBG `SecureRandom`, PKCS12 default keystore | JEPs 287, 273, 229 | Standard | `security` | `PlatformAdditionsTest`, `BehaviourRegressionTest` |
| Serialization filters (`ObjectInputFilter`) | JEP 290 | Standard | `serialfilter` | `PlatformAdditionsTest` |
| Compact strings, indified string concatenation | JEP 254, JEP 280 | JVM / tooling | `jvm` | `PlatformAdditionsTest`, `JvmToolingIntegrationTest` |
| Multi-release JAR files | JEP 238 | Standard (tooling) | `samples/multirelease` | `MultiReleaseJarIntegrationTest` |
| `javac --release N` (compile for older platforms) | JEP 247 | Standard (tooling) | used by this module's pom and the tests | `CompilerChecksIntegrationTest`, `MultiReleaseJarIntegrationTest` |
| Unified JVM logging `-Xlog`, G1 as default GC | JEP 158, 271, 248 | JVM / tooling | none | `JvmToolingIntegrationTest` |
| HTTP/2 client | JEP 110 | Incubator (`jdk.incubator.httpclient`; became standard `java.net.http` in 11) | README only | none |
| `jlink`, JMOD format, AOT `jaotc`, segmented code cache, HTML5/searchable javadoc, platform logging API, DTLS, TLS ALPN, OCSP stapling, CLDR default locale data, Unicode 8 | JEPs 282, 261, 295, 197, 224/225, 264, 219, 244, 249, 252, 267 | JVM / tooling, no code | README only | none |

Test counts (JDK 11 with `--release 9`, `make test`): unit 55, integration 19, regression 65.

---

## Module system (JEP 261, JEP 200)

**What it is.** A module is a named group of packages with a `module-info.java` that says which
modules it `requires`, which packages it `exports` (and `opens` for reflection), which services it
`uses` and which it `provides`. The JDK itself is modular (`java.base`, `java.sql`, ...).

**Problem it solves.** "JAR hell": the class path is a flat list where missing jars show up as
`NoClassDefFoundError` at run time, two versions of a library silently shadow each other, and
every public class is reachable by everyone. Modules give *reliable configuration* (checked at
startup) and *strong encapsulation* (non-exported packages are invisible, even to reflection).

```java
// samples/modules/com.shop.pricing/module-info.java
module com.shop.pricing {
    exports com.shop.pricing.api;          // only the API package is public
    uses com.shop.pricing.api.PriceRule;   // ServiceLoader may look this up
}
// samples/modules/com.shop.discount/module-info.java
module com.shop.discount {
    requires com.shop.pricing;
    provides com.shop.pricing.api.PriceRule with com.shop.discount.TenPercentOff;
}
```

`ModulesIntegrationTest` compiles the three sample modules with
`javac --module-source-path samples/modules`, runs `java --module-path out -m com.shop.app/com.shop.app.Main`,
shows that removing the provider module removes the rule, and that importing
`com.shop.pricing.internal` from another module fails with "does not export".
`ModulesExample` shows the runtime side: `Class.getModule()`, `Module.isExported`,
`ModuleDescriptor.newModule(...)` and the boot `ModuleLayer`.

**When to use it.** Libraries that want a real API boundary; applications built into a small
runtime image with `jlink`. Ordinary class path applications keep working unchanged (all their
code lives in the *unnamed module*).

**Common mistakes.** Splitting one package across two modules (not allowed). Forgetting `opens`
for packages that frameworks reflect on (JPA, Jackson). Reaching for `--add-opens` permanently
instead of fixing the dependency. Writing `module-info.java` before every dependency has an
`Automatic-Module-Name`.

## Private interface methods (JEP 213)

**What it is.** Interfaces may declare `private` and `private static` methods.

**Problem it solves.** Java 8 default methods could not share code without exposing a public
helper to every implementer.

```java
public interface AuditLog {
    void write(String line);
    default void info(String m) { write(format("INFO", m)); }
    default void warn(String m) { write(format("WARN", m)); }
    private String format(String level, String m) { return "[" + level + "] " + sanitize(m); }
    private static String sanitize(String m) { return m == null ? "(null)" : m.trim(); }
}
```

**When to use it.** Whenever two default or static methods share logic.
**Common mistakes.** A private interface method cannot be `default` or `abstract`, and it is not
inherited: implementations cannot call it. Compiling with `--release 8` rejects it (see
`CompilerChecksIntegrationTest`).

## Milling Project Coin (JEP 213)

**What it is.** Small fixes to the Java 7 "Project Coin" features:
try-with-resources on an existing effectively-final variable (`try (in) {...}`), diamond with
anonymous classes (`new Comparator<>() {...}`), `@SafeVarargs` on private instance methods,
and `_` is no longer a legal identifier (reserved for later use as the unnamed variable).

```java
static String readAndClose(InputStream in) throws IOException {
    try (in) {                         // Java 7/8 needed: try (InputStream in2 = in)
        return new String(in.readAllBytes(), UTF_8);
    }
}
Comparator<String> byLast = new Comparator<>() {   // diamond + anonymous class
    public int compare(String a, String b) { return Character.compare(a.charAt(a.length() - 1), b.charAt(b.length() - 1)); }
};
```

**Common mistakes.** The variable must be final or effectively final (reassigning it is a
compile error). Diamond with an anonymous class only works when the inferred type is denotable.
`@SafeVarargs` is still rejected on public, non-final instance methods because they can be
overridden.

## Collection factory methods (JEP 269)

**What it is.** `List.of`, `Set.of`, `Map.of` (0 to 10 pairs), `Map.ofEntries(Map.entry(k, v)...)`.

**Problem it solves.** `Collections.unmodifiableList(Arrays.asList(...))` and static-block maps.

```java
static final Map<Integer, String> STATUS = Map.ofEntries(
        Map.entry(200, "OK"), Map.entry(404, "Not Found"));
List<String> weekend = List.of("SAT", "SUN");
```

**When to use it.** Constants, test data, return values that callers must not change.
**Common mistakes.** They are *immutable* (every mutator throws `UnsupportedOperationException`),
*null-hostile* (`List.of(null)` and even `List.of("a").contains(null)` throw NPE), `Set.of`/`Map.of`
throw on duplicates, and `Set.of`/`Map.of` iteration order is deliberately unspecified and can
change between runs: sort before printing (the demo does).

## Stream additions

**What it is.** `takeWhile(p)` / `dropWhile(p)` (take or skip the *leading* run that matches),
`Stream.iterate(seed, hasNext, next)` (a for-loop as a stream), `Stream.ofNullable(x)`, and
`Collectors.filtering` / `Collectors.flatMapping` for use inside `groupingBy`.

```java
readings.stream().takeWhile(t -> t < 30).collect(toList()); // stops at the first 31
Stream.iterate(1, x -> x < 100, x -> x * 2);                 // 1, 2, 4 ... 64
orders.collect(groupingBy(Order::customer,
        filtering(o -> o.amount() >= 100, mapping(Order::amount, toList()))));
```

**When to use it.** Sorted or time-ordered data (take until a threshold); streams of
possibly-null values; per-group filtering where empty groups must still appear.
**Common mistakes.** `takeWhile` is not `filter`: later matching elements are dropped. On an
unordered stream the result is not well defined. `filter` *before* `groupingBy` removes keys
that `filtering` *inside* it keeps as empty lists.

## Optional additions

**What it is.** `ifPresentOrElse(action, emptyAction)`, `or(() -> otherOptional)`, `stream()`.

```java
Optional<String> v = cache(key).or(() -> database(key)).or(() -> Optional.of("default"));
keys.stream().map(this::find).flatMap(Optional::stream).collect(toList()); // drop empties
```

**Common mistakes.** `or` takes a *supplier of Optional* (lazy); `orElseGet` returns a plain value.

## Process API (JEP 102)

**What it is.** `ProcessHandle.current()`, `pid()`, `info()` (command, arguments, start time,
user), `children()`, `descendants()`, `allProcesses()`, `onExit()` (a `CompletableFuture`),
`destroy()`.

```java
long pid = ProcessHandle.current().pid();
Process p = new ProcessBuilder(java, "-version").start();
int code = p.onExit().thenApply(Process::exitValue).get();
```

**When to use it.** Supervisors, test harnesses, tools that clean up child processes.
**Common mistakes.** Every `info()` field is `Optional`: some are empty on some operating systems
or for other users' processes. Never print pids in deterministic output.

## Flow API (JEP 266)

**What it is.** `java.util.concurrent.Flow` holds the four Reactive Streams interfaces
(`Publisher`, `Subscriber`, `Subscription`, `Processor`); `SubmissionPublisher` is a ready
publisher with per-subscriber buffers.

```java
try (SubmissionPublisher<String> pub = new SubmissionPublisher<>()) {
    pub.subscribe(subscriber);            // subscriber calls subscription.request(n)
    items.forEach(pub::submit);           // blocks when a subscriber's buffer is full
}                                         // close() -> onComplete
```

**When to use it.** As the common interface between reactive libraries; small in-process
pipelines with back-pressure. **Common mistakes.** Forgetting `request(n)` (nothing ever
arrives), calling `request` with `n <= 0` (an error), not closing the publisher (no `onComplete`).

## CompletableFuture additions (JEP 266)

**What it is.** `orTimeout`, `completeOnTimeout`, `CompletableFuture.delayedExecutor`,
`failedFuture`, `completedStage`, `copy`, `minimalCompletionStage`, `completeAsync`,
`newIncompleteFuture`.

```java
lookup.completeOnTimeout(cachedAnswer, 100, MILLISECONDS);   // fallback instead of waiting
lookup.orTimeout(1, SECONDS);                                 // or fail with TimeoutException
```

**Common mistakes.** `orTimeout` failure arrives wrapped in `CompletionException` from
`join()`; the original task is *not* cancelled, it just no longer matters.

## Variable handles (JEP 193) and method handles (JEP 274)

**What it is.** `VarHandle` (from `MethodHandles.lookup().findVarHandle(...)` or
`arrayElementVarHandle`) gives atomic and ordered access to fields and array elements:
`compareAndSet`, `getAndAdd`, `setRelease`/`getAcquire`, `getVolatile`. It replaces
`sun.misc.Unsafe` and the `Atomic*FieldUpdater` classes. JEP 274 added combinators such as
`countedLoop`, `tryFinally`, `arrayConstructor`, `zero`, `empty`. `Thread.onSpinWait()`
(JEP 285) hints the CPU inside busy-wait loops.

```java
private static final VarHandle COUNT;
static {
    try {                              // findVarHandle throws checked exceptions
        COUNT = MethodHandles.lookup().findVarHandle(Counter.class, "count", int.class);
    } catch (ReflectiveOperationException e) { throw new ExceptionInInitializerError(e); }
}
private volatile int count;
int next() { return (int) COUNT.getAndAdd(this, 1); }
```

**When to use it.** Lock-free data structures and library internals. Application code should
prefer `AtomicInteger` and friends. **Common mistakes.** Casting the result wrongly (the call is
signature-polymorphic: `(int) COUNT.getAndAdd(this, 1)` with exactly the right types).
`MethodHandles.dropReturn` arrived only in Java 16; on 9 use `asType(... void ...)`.

## Stack-Walking API (JEP 259)

**What it is.** `StackWalker.getInstance(options).walk(stream -> ...)` gives a lazy stream of
frames; `getCallerClass()` needs `RETAIN_CLASS_REFERENCE`.

```java
Optional<Integer> line = StackWalker.getInstance().walk(s -> s
        .filter(f -> f.getMethodName().equals("demo")).findFirst().map(StackFrame::getLineNumber));
```

**Common mistakes.** Letting the stream escape `walk` (it is closed afterwards); calling
`getCallerClass()` without the option (`UnsupportedOperationException`).

## Objects, InputStream, Arrays and other small API additions

* `Objects.requireNonNullElse(x, def)`, `requireNonNullElseGet(x, supplier)`,
  `checkIndex(i, length)`, `checkFromToIndex`, `checkFromIndexSize`.
* `InputStream.transferTo(out)`, `readAllBytes()`, `readNBytes(buf, off, len)`.
* `Arrays.equals/compare/mismatch` for whole arrays and ranges; `Arrays.compareUnsigned`.
* `Matcher.results()`, `Matcher.replaceAll(Function<MatchResult,String>)`, `Scanner.tokens()`,
  `Scanner.findAll(pattern)`.
* `LocalDate.datesUntil(end, step)`, `LocalDate.ofInstant`, `Duration.toDaysPart()`...,
  `Duration.dividedBy(Duration)`, `Duration.truncatedTo`, `Math.fma`, `Math.multiplyExact(long,int)`,
  `Math.floorMod(long,int)`, `BigInteger.sqrt`, `BigDecimal.sqrt`, `Enumeration.asIterator()`.

```java
try (in; out) { in.transferTo(out); }                      // copy a stream in one call
int index = Objects.checkIndex(i, values.length);        // IndexOutOfBoundsException otherwise
List<LocalDate> days = start.datesUntil(end).collect(toList()); // end is exclusive
```

**Common mistakes.** `readAllBytes` on a huge or endless stream (it buffers everything);
`datesUntil` excludes `end`; `Arrays.mismatch` returns `-1` for equal arrays, not `0`.

## Enhanced deprecation (JEP 277)

`@Deprecated(since = "3.0", forRemoval = true)` marks a *terminal* deprecation: javac prints a
"removal" warning for every use by default, where a plain deprecation gives one summary note until you
pass `-Xlint:deprecation`. The JDK uses it (`Object.finalize` was
`since = "9"`; later releases made it `forRemoval`). The `jdeprscan` tool lists uses of
deprecated JDK APIs in a jar. **Mistake:** deprecating without telling users what to use instead
(put it in `@deprecated` Javadoc).

## Version strings (JEP 223)

`java -version` now prints `9`, `9.0.4+11`, ... instead of `1.9.0_xx`, and `Runtime.version()`
parses it: `major()`, `minor()`, `security()`, `pre()`, `build()`, `optional()`. Versions compare
numerically (`9.0.10` > `9.0.2`) and a pre-release sorts before its release.
**Mistake:** code that parses `System.getProperty("java.version")` expecting `"1."`: it breaks.
(Java 10 renamed the accessors to `feature()`, `interim()`, `update()`, `patch()`.)

## JShell (JEP 222)

`jshell` is a REPL: type `int x = 6 * 7;`, `x + 1`, method declarations, `/vars`, `/methods`,
`/imports`, `/save`, `/open`. The `jdk.jshell` API exposes the same engine:

```java
try (JShell shell = JShell.builder().executionEngine("local").build()) {
    shell.eval("int x = 6 * 7;").forEach(e -> System.out.println(e.value()));   // 42
}
```

**Mistake:** the API starts with *no* imports; the `jshell` tool adds `java.util.*`,
`java.util.stream.*` and friends through its default startup script (the demo shows both).

## UTF-8 resource bundles (JEP 226)

`.properties` bundles are read as UTF-8 (falling back to ISO-8859-1 if the file is not valid
UTF-8), so `greeting=Grüß Gott` works without `\u00fc` escapes or `native2ascii`.
**Mistake:** this applies to `PropertyResourceBundle` loaded by `ResourceBundle`;
`java.util.Properties.load(InputStream)` still reads ISO-8859-1 (use `load(Reader)`).

## Security: SHA-3, DRBG, PKCS12 (JEPs 287, 273, 229)

`MessageDigest.getInstance("SHA3-256")`; `SecureRandom.getInstance("DRBG",
DrbgParameters.instantiation(256, PR_AND_RESEED, personalization))`; the default keystore type is
now `pkcs12` instead of the proprietary `jks` (existing JKS files are still read).

## Serialization filters (JEP 290)

`ObjectInputFilter` checks each class, array size, depth and byte count *before* an object is
created: `ObjectInputFilter.Config.createFilter("com.shop.Order;java.base/*;!*")` or a lambda,
set per stream with `ois.setObjectInputFilter(...)` or JVM-wide with `-Djdk.serialFilter=...`.
**Mistake:** deny-lists; always end an allow-list with `!*`.

## Compact strings (JEP 254) and indified string concatenation (JEP 280)

JVM-level changes with no API: Latin-1 strings use one byte per char internally, and javac
compiles `+` on strings to `invokedynamic` (`StringConcatFactory`) so the JVM can pick the
concatenation strategy. Programs behave exactly the same.

`JvmToolingIntegrationTest` checks both on `StringConcatExample`. It reads the bytecode with `javap`:
one `invokedynamic` to `makeConcatWithConstants`, where the same line compiled with `--release 8` is a
chain of `StringBuilder.append` calls. It also runs the demo in a second JVM with `-XX:-CompactStrings`:
the output is identical, while the array behind `"hello"` takes 10 bytes instead of 5. One character
outside Latin-1 (such as the euro sign) makes the whole string use two bytes per character with or
without the flag.

## Multi-release JARs (JEP 238) and `--release` (JEP 247)

A jar with `Multi-Release: true` may hold `META-INF/versions/9/com/mr/Version.class` next to the
root `com/mr/Version.class`; Java 9+ loads the versioned class, Java 8 the root one.
`jar --create --file mr.jar -C base . --release 9 -C java9 .` builds it
(`MultiReleaseJarIntegrationTest` builds one with the in-process `jar` tool and reads it with
`new JarFile(file, true, OPEN_READ, Runtime.Version.parse("8"))`).
`javac --release N` compiles against the *exact* API of release N, unlike `-source/-target`,
which happily lets you call methods that do not exist on the older runtime.

## Unified logging and G1 by default (JEPs 158, 271, 248)

`-Xlog:gc`, `-Xlog:gc*:file=gc.log:time,uptime`, `-Xlog:help` replace `-XX:+PrintGCDetails`,
`-Xloggc` and friends. G1 became the default collector on server-class machines.
`JvmToolingIntegrationTest` launches `java -XX:+UseG1GC -Xlog:gc=info -version` and checks for
"Using G1".

## HTTP/2 client (JEP 110, incubator)

`jdk.incubator.httpclient` shipped as an *incubator module* (needs `--add-modules
jdk.incubator.httpclient`, API in package `jdk.incubator.http`). It changed before becoming the
standard `java.net.http.HttpClient` in Java 11, so this tutorial documents it only; see the
java-11 folder for the final API.

---

## How to run

* JDK: the version in `.java-version` (9). Without a JDK 9, use JDK 11 and the release flag,
  which makes javac accept only the Java 9 API:
  `JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64 make test` (the pom already sets
  `maven.compiler.release=9`).
* `make test-unit`, `make test-integration`, `make test-regression`, `make test` (all three),
  `make golden` (rewrite `tests/regression/golden/*.txt`, then review the diff), `make clean`.
* One demo: `mvn -q compile && java -cp target/classes com.tutorials.java9.streams.StreamAdditionsExample`
* The module sample by hand:
  `javac -d out --module-source-path samples/modules $(find samples/modules -name '*.java')`
  then `java --module-path out -m com.shop.app/com.shop.app.Main`.

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/`. From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java9.modules.ModulesExample   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make (this version needs no JVM flags: the pom gives the test JVM none):

```bash
mvn -q compile && java -cp target/classes com.tutorials.java9.modules.ModulesExample
```

### Main class per feature

| Feature | Main class |
|---|---|
| Regex/Scanner: `Matcher.results`, `replaceAll(Function)`, `Scanner.tokens`/`findAll` | `com.tutorials.java9.apiadditions.TextAdditionsExample` |
| java.time/math: `datesUntil`, `Duration.toXxxPart`, `Math.fma`, `BigInteger.sqrt` | `com.tutorials.java9.apiadditions.TimeAndMathAdditionsExample` |
| `Arrays.equals`(ranges)/`compare`/`mismatch` | `com.tutorials.java9.arrays.ArraysAdditionsExample` |
| Collection factories `List/Set/Map.of`, `Map.ofEntries` | `com.tutorials.java9.collectionfactories.CollectionFactoriesExample` |
| CompletableFuture `orTimeout`/`completeOnTimeout`/`delayedExecutor`/`failedFuture`/`copy` | `com.tutorials.java9.completablefuture.CompletableFutureAdditionsExample` |
| Enhanced deprecation `@Deprecated(since, forRemoval)` | `com.tutorials.java9.deprecation.EnhancedDeprecationExample` |
| Reactive Streams `Flow` + `SubmissionPublisher` | `com.tutorials.java9.flow.FlowExample` |
| Private interface methods | `com.tutorials.java9.interfaceprivatemethods.PrivateInterfaceMethodsExample` |
| `InputStream.transferTo`/`readAllBytes`/`readNBytes` | `com.tutorials.java9.io.InputStreamAdditionsExample` |
| JShell (REPL) and its `jdk.jshell` API | `com.tutorials.java9.jshell.JShellApiExample` |
| Compact strings, indified string concatenation | `com.tutorials.java9.jvm.StringConcatExample` |
| Module system (JPMS) | `com.tutorials.java9.modules.ModulesExample` |
| `Objects.requireNonNullElse(Get)`, `checkIndex`... | `com.tutorials.java9.objects.ObjectsAdditionsExample` |
| Optional `ifPresentOrElse`/`or`/`stream` | `com.tutorials.java9.optional.OptionalAdditionsExample` |
| Process API (`ProcessHandle`) | `com.tutorials.java9.processapi.ProcessApiExample` |
| Milling Project Coin | `com.tutorials.java9.projectcoin.ProjectCoinExample` |
| UTF-8 property resource bundles | `com.tutorials.java9.resourcebundles.Utf8ResourceBundleExample` |
| SHA-3, DRBG `SecureRandom`, PKCS12 default keystore | `com.tutorials.java9.security.SecurityAdditionsExample` |
| Serialization filters (`ObjectInputFilter`) | `com.tutorials.java9.serialfilter.SerializationFilterExample` |
| Stack-Walking API (`StackWalker`) | `com.tutorials.java9.stackwalker.StackWalkerExample` |
| Stream `takeWhile`/`dropWhile`/`iterate`/`ofNullable`, new collectors | `com.tutorials.java9.streams.StreamAdditionsExample` |
| Enhanced method handles | `com.tutorials.java9.varhandles.MethodHandlesExample` |
| Variable handles (`VarHandle`) + `Thread.onSpinWait` | `com.tutorials.java9.varhandles.VarHandleExample` |
| New version-string scheme, `Runtime.Version` | `com.tutorials.java9.versionstring.RuntimeVersionExample` |

## Upgrading from Java 8

* **Internal APIs are encapsulated.** `sun.misc.BASE64Encoder`, `sun.reflect.*` and most
  `com.sun.*` internals are inaccessible at compile time; at run time Java 9 still allows deep
  reflection with an "illegal reflective access" warning (`--illegal-access=permit`; denied by
  default from Java 16). Run `jdeps --jdk-internals app.jar` to find uses. `sun.misc.Unsafe`
  stays reachable through `jdk.unsupported`.
* **Java EE modules are not resolved by default.** JAXB, JAX-WS, `javax.activation`,
  `javax.annotation` and CORBA need `--add-modules java.se.ee` (deprecated for removal; removed
  in Java 11): better add the standalone libraries as dependencies.
* **`rt.jar` and `tools.jar` are gone**, as are the extension (`lib/ext`) and endorsed-standards
  mechanisms and `-Xbootclasspath/p`. The application class loader is no longer a
  `URLClassLoader`, so `(URLClassLoader) ClassLoader.getSystemClassLoader()` fails.
* **Version string** is `9.x.y`; code that parses `"1.8"` must change (`Runtime.version()`).
* **G1 is the default GC** (was Parallel): pause and throughput characteristics change.
  GC logging flags are replaced by `-Xlog`; several old GC combinations were removed (JEP 214).
* **CLDR locale data is the default** (JEP 252): some formatted dates, numbers and currency
  symbols differ; `-Djava.locale.providers=COMPAT,CLDR` restores the old data.
* `_` is a keyword; `Object.finalize`, the Applet API and `Observable` are deprecated.
* Compile with `--release 8` (not `-source/-target 8`) when you must still run on Java 8:
  for example `ByteBuffer.flip()` gained a covariant return type in 9, and code compiled against
  it fails on 8 with `NoSuchMethodError`.
* Removed tools and options: `hprof` agent, `jhat`, launch-time JRE version selection
  (`-version:`), `javac -source/-target 1.5`.

Java 9 has no preview features (the preview mechanism arrived in Java 12).
