# Java 25: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-25.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

> **Released:** 16 September 2025 · **LTS:** yes (the LTS after Java 21)
> · **JDK for this folder:** 25 (see `.java-version`)

Java 25 is the long-term-support release that collects two years of previews into final
features. Beginners get compact source files (`void main()` with no class around it) and the
new `java.lang.IO` class; everyone gets module imports, flexible constructor bodies, scoped
values and the Key Derivation Function API as standard features. On the JVM side compact object
headers become a product option, AOT caches are easier to create (one command) and remember
method profiles, JFR learns to time and trace individual methods, and generational Shenandoah
is a product mode. Stable values, PEM encodings, structured concurrency and primitive patterns
are still previews.

Every feature below has a package under `src/main/java/com/tutorials/java25` with a runnable
`demo`, unit tests in `tests/unit`, and a golden output in `tests/regression/golden`. Preview and
incubator code lives under `com.tutorials.java25.preview` and in the `preview` sub-packages of the
tests, so it is easy to see what is not final yet.

## Features

| Feature | JEP / API | Status | Package | Tests |
|---|---|---|---|---|
| Compact source files and instance main methods, `java.lang.IO` | JEP 512 | Standard | `compactsource` + `samples/compact` | `LanguageFeaturesTest$CompactSourceFiles`, `SourceLaunchIntegrationTest`, `BehaviourRegressionTest` |
| Module import declarations (`import module java.base;`) | JEP 511 | Standard | `moduleimports` + `samples/moduleimports` | `LanguageFeaturesTest$ModuleImports`, `SourceLaunchIntegrationTest` |
| Flexible constructor bodies (statements before `super(...)`) | JEP 513 | Standard | `flexibleconstructors` | `LanguageFeaturesTest$FlexibleConstructors` |
| Scoped values | JEP 506 | Standard | `scopedvalues` | `ScopedValuesTest`, `BehaviourRegressionTest` |
| Key Derivation Function API (`javax.crypto.KDF`, HKDF) | JEP 510 | Standard | `kdf` | `KeyDerivationTest`, `SecureMessagingIntegrationTest` |
| JFR method timing and tracing, CPU-time profiling, cooperative sampling | JEP 520, 509, 518 | JVM / tooling (with `jdk.jfr` API) | `jfr` | `ToolingUnitTest` |
| Compact object headers | JEP 519 | JVM / tooling (product option) | `jvmfeatures` | `ToolingUnitTest`, `JvmLaunchIntegrationTest` |
| Generational Shenandoah | JEP 521 | JVM / tooling (product mode) | `jvmfeatures` | `JvmLaunchIntegrationTest` |
| AOT command-line ergonomics and AOT method profiling | JEP 514, 515 | JVM / tooling | `aotcache` | `ToolingUnitTest`, `JvmLaunchIntegrationTest` |
| `Reader.readAllAsString`, `Reader.readAllLines`, `CharSequence.getChars`, `stdin.encoding` | API | Standard | `ioapis` | `SmallApisTest$ReaderApis` |
| `Math.powExact`, `unsignedPowExact`, `unsignedMultiplyExact` | API | Standard | `mathapis` | `SmallApisTest$ExactArithmetic` |
| `Deflater` / `Inflater` implement `AutoCloseable` | API | Standard | `zipapis` | `SmallApisTest$ZipApis` |
| `ForkJoinPool` is a `ScheduledExecutorService`, `submitWithTimeout` | API | Standard | `forkjoin` | `SmallApisTest$ForkJoinScheduling` |
| `HttpResponse.BodyHandlers.limiting`, `HttpResponse.connectionLabel` | API | Standard | `httpclient` | `GoldenOutputTest`, `ConcurrentFetchIntegrationTest` |
| SHAKE128-256 / SHAKE256-512 `MessageDigest` algorithms | API | Standard | `securityapis` | `SmallApisTest$ShakeDigests` |
| Stable values | JEP 502 | Preview (1st) | `preview.stablevalues` | `StableValuesTest`, `PreviewBehaviourRegressionTest` |
| Structured concurrency | JEP 505 | Preview (5th) | `preview.structuredconcurrency` | `StructuredConcurrencyTest`, `ConcurrentFetchIntegrationTest` |
| Primitive types in patterns, `instanceof` and `switch` | JEP 507 | Preview (3rd) | `preview.primitivepatterns` | `PrimitivePatternsTest` |
| PEM encodings of cryptographic objects | JEP 470 | Preview (1st) | `preview.pem` | `PemAndVectorTest$Pem`, `PreviewBehaviourRegressionTest` |
| Vector API | JEP 508 | Incubator (10th) | `preview.vectorapi` | `PemAndVectorTest$Vector` |
| Remove the 32-bit x86 port | JEP 503 | Removal, no code | – | – |
| JFR cooperative sampling | JEP 518 | JVM / tooling, no code (internal) | – | – |

## Compact source files and instance main methods (JEP 512)

**What it is.** A source file may contain methods and fields with no class around them; the
compiler wraps them in an implicit, final class named after the file. `main` may be an instance
method without parameters (`void main()`), in any class, not only in compact files. The new class
`java.lang.IO` offers `IO.println`, `IO.print` and `IO.readln` for console programs. A compact file
automatically imports the whole `java.base` module.

**The problem it solves.** "Hello world" needed `public class`, `public static void main(String[] args)`
and `System.out.println`: five concepts before the first line of logic. Scripts and teaching code
paid that ceremony every time.

```java
// samples/compact/Greeting.java, run with: java samples/compact/Greeting.java
final List<String> releases = List.of("Java 21", "Java 25"); // List: java.base is imported
String greet(String who) { return "Hello, " + who + "!"; }
void main() {
    IO.println(greet("compact source file"));
}
```

**When to use it.** Small tools, scripts, exercises, prototypes. When the program grows, add a
`class Greeting { ... }` around the same members: nothing else has to change.

**Common mistakes.** Calling `println(...)` without `IO.`: the previews statically imported the
IO methods, Java 25 does not (`BehaviourRegressionTest.compactSourceFilesNoLongerStaticallyImportIoMethods`).
`IO` moved from `java.io` (preview) to `java.lang`. The implicit class cannot be referenced from
other code, so do not try to make a library out of a compact file.

**Which `main` runs.** With several candidates the parameter decides, not `static`: `main(String[])`
wins over `main()`, whether each is static or an instance method. Inherited methods count too, so a
`main(String[])` in a superclass is started instead of the `main()` you just wrote in the subclass. A
private `main` is never a candidate. Only the first preview, in Java 21, tried static methods first;
that order was dropped in Java 22 (`SourceLaunchIntegrationTest.mainWithArgumentsWinsOverMainWithoutStaticOrNot`).

## Module import declarations (JEP 511)

**What it is.** `import module java.sql;` imports every public top-level type in every package
that the module exports, plus the packages of the modules it `requires transitive`
(`java.sql` brings `java.xml` along). Works in ordinary class-path code, not only in modules.

**The problem it solves.** Long import lists, or `import java.util.*; import java.util.stream.*; ...`
one package at a time.

```java
import module java.base;   // List, Map, Path, Collectors, ... in one line

Map<Integer, List<String>> byLength = words.stream()
        .collect(Collectors.groupingBy(String::length, TreeMap::new, Collectors.toList()));
```

**When to use it.** Scripts, tests, teaching code, and classes that use many types from one
module.

**Common mistakes.** Ambiguity: `import module java.base;` plus `import module java.desktop;`
makes `List` ambiguous (`java.util.List` vs `java.awt.List`), a compile error. Fix it with a
single-type import, which always wins (`samples/moduleimports/Ambiguous.java` vs `Resolved.java`,
compiled in `SourceLaunchIntegrationTest`).

## Flexible constructor bodies (JEP 513)

**What it is.** Statements may appear before `super(...)` or `this(...)` in a constructor (the
"prologue"). They may not use `this`, but they may validate arguments, compute values, and
assign the class's own fields.

**The problem it solves.** Validation had to be squeezed into a static helper call inside the
`super(...)` argument list, and a superclass constructor that called an overridden method saw the
subclass fields still at their default values.

```java
PositiveRange(int low, int high) {
    if (low <= 0) {                                       // fail fast, before Range() runs
        throw new IllegalArgumentException("low must be positive: " + low);
    }
    super(low, high);
}

Circle(double radius) {
    this.radius = radius;   // assigned BEFORE Shape() calls describe()
    super();
}
```

**When to use it.** Argument checks, argument preparation shared by several `super` arguments,
and initialising fields that a superclass constructor might observe.

**Common mistakes.** Reading a field or calling an instance method in the prologue (compile
error: `this` is not available yet). Assigning a field that already has an initializer.

## Scoped values (JEP 506)

**What it is.** `ScopedValue<T>` is an immutable, bounded alternative to `ThreadLocal`: a value
is bound for the duration of one call (`ScopedValue.where(KEY, v).run(...)` / `.call(...)`), every
method in that call can `KEY.get()` it, and the binding disappears when the call returns, even on
exceptions. Child threads forked by a structured-concurrency scope inherit the bindings.

**The problem it solves.** `ThreadLocal`s are mutable and live until someone remembers `remove()`,
and an `InheritableThreadLocal` copies its values into every child thread; with millions of virtual
threads that is a leak and a cost.

```java
static final ScopedValue<String> CURRENT_USER = ScopedValue.newInstance();

String handle(String user) {
    return ScopedValue.where(CURRENT_USER, user).call(ScopedValuesExample::auditLine);
}
String auditLine() { return "user=" + CURRENT_USER.orElse("anonymous"); }
```

**When to use it.** Request context (user, trace id, transaction) passed through framework code
that you cannot add parameters to.

**Common mistakes.** Calling `get()` outside a binding (`NoSuchElementException`; use `isBound()`
or `orElse`). Expecting a plain `new Thread(...)` to see the binding: it does not. The methods
`callWhere` / `runWhere` of the older previews are gone since Java 24
(`scopedValueApiHasNoCallWhereOrRunWhere`).

## Key Derivation Function API (JEP 510)

**What it is.** `javax.crypto.KDF` with `HKDF-SHA256/384/512`. `HKDFParameterSpec.ofExtract()`,
`expandOnly(...)` and `thenExpand(...)` describe the RFC 5869 steps; `deriveKey` returns a
`SecretKey`, `deriveData` returns bytes.

**The problem it solves.** Turning a shared secret (from ECDH, ML-KEM, a password hash) into
several purpose-bound keys needed hand-written HMAC code or a third-party library.

```java
KDF hkdf = KDF.getInstance("HKDF-SHA256");
AlgorithmParameterSpec spec = HKDFParameterSpec.ofExtract()
        .addIKM(sharedSecret).addSalt(salt)
        .thenExpand("orders-encryption".getBytes(UTF_8), 32);
SecretKey aesKey = hkdf.deriveKey("AES", spec);
```

**When to use it.** Whenever a key is derived from another secret; give every purpose its own
`info` string so keys are independent (`SecureMessagingIntegrationTest.keyBoundToAnotherPurposeCannotDecrypt`).

**Common mistakes.** Asking for more than 255 × hash-length bytes
(`InvalidAlgorithmParameterException`). Reusing one derived key for several purposes. Treating HKDF
as a password hash: it is not slow on purpose; use PBKDF2 for passwords.

## JFR: method timing and tracing, CPU-time profiling (JEPs 520, 509, 518)

**What it is.** Two new JFR events, `jdk.MethodTiming` and `jdk.MethodTrace`, enabled per method
with a filter (`-XX:StartFlightRecording:method-timing='com.example.Foo::bar'`, or the
`filter` setting through the `jdk.jfr` API). JEP 509 adds `jdk.CPUTimeSample` (experimental, Linux)
which samples by CPU time instead of wall time. JEP 518 changes how JFR walks stacks internally
(safer, no API).

**The problem it solves.** Timing one method used to need a Java agent, bytecode instrumentation
or hand-written `System.nanoTime()` code.

```java
try (Recording r = new Recording()) {
    r.enable("jdk.MethodTiming").with("filter", MethodTimingExample.class.getName() + "::fib");
    r.start();
    fib(3);
    r.stop();
    // read the recording with RecordingFile.readAllEvents(...): field "invocations"
}
```

**When to use it.** Production diagnosis of one suspect method; tracing who calls a method.

**Common mistakes.** A broad filter (whole packages) adds real overhead; keep it narrow. The demo
prints only counts, never durations, because durations change every run.

## JVM features: compact object headers, generational Shenandoah (JEPs 519, 521)

**What it is.** `-XX:+UseCompactObjectHeaders` shrinks every object header from 12 to 8 bytes on
64-bit platforms; in Java 25 it is a product flag (no `-XX:+UnlockExperimentalVMOptions`), still
off by default. `-XX:+UseShenandoahGC -XX:ShenandoahGCMode=generational` is a product mode now.

**The problem it solves.** Header overhead is 10-20 % of the heap in object-heavy applications;
generational collection makes Shenandoah cheaper for short-lived objects.

```bash
java -XX:+UseCompactObjectHeaders -XX:+PrintFlagsFinal -version | grep UseCompactObjectHeaders
java -XX:+UseShenandoahGC -XX:ShenandoahGCMode=generational -version
```

The package checks this by launching a child JVM (`support.JavaLauncher`) and reading
`-XX:+PrintFlagsFinal`. Shenandoah is not included in every vendor's build, so the integration test
checks for it first.

**Common mistakes.** Expecting compact headers to be on by default (they are not in 25). Code that
relies on `Unsafe` object-layout offsets breaks with compact headers.

## AOT cache ergonomics and method profiling (JEPs 514, 515)

**What it is.** Java 24 (JEP 483) needed two commands to build an AOT cache (record a
configuration, then create the cache). Java 25 does both with `-XX:AOTCacheOutput=app.aot` in a
single training run, and the cache now also stores method execution profiles, so the JIT reaches
peak speed sooner.

```bash
java -XX:AOTCacheOutput=app.aot -cp app.jar com.example.App   # training run
java -XX:AOTCache=app.aot -cp app.jar com.example.App         # production run
```

`AotCacheExample` builds these command lines; `JvmLaunchIntegrationTest` really packs a JAR, trains
a cache and runs with `-XX:AOTMode=on` (which fails if the cache cannot be used).

**Common mistakes.** The class path must contain JAR files only: with a directory of classes on it the
training run stops with "Cannot have non-empty directory in paths" and writes no cache. Production
must use the same class path (it may only add entries at the end); otherwise the JVM prints a warning
and starts without the cache, or refuses to start if you add `-XX:AOTMode=on`.

## Small API additions

* **`Reader.readAllAsString()` / `readAllLines()`**: read the rest of a `Reader` in one call;
  `CharSequence.getChars(...)` copies characters from any `CharSequence`; the new
  `stdin.encoding` system property says how to decode `System.in`.
* **`Math.powExact(int, int)`, `unsignedPowExact`, `unsignedMultiplyExact`**: throw
  `ArithmeticException` instead of overflowing; `(int) Math.pow(3, 20)` silently clamps.
* **`Deflater` / `Inflater` are `AutoCloseable`**: use try-with-resources so native memory is
  freed; using one after `close()` throws `IllegalStateException`.
* **`ForkJoinPool` implements `ScheduledExecutorService`**, plus `submitWithTimeout(task, timeout,
  unit, timeoutAction)`. With no timeout action the task is cancelled; with one, the action runs (it
  can complete the task with a fallback value) and then the running code is interrupted. Code that
  ignores interruption keeps its worker busy.
* **`HttpResponse.BodyHandlers.limiting(handler, maxBytes)`** rejects oversized bodies with an
  `IOException`; **`HttpResponse.connectionLabel()`** tells which connection served a response.
* **SHAKE128-256 and SHAKE256-512** are available as fixed-length `MessageDigest` algorithms.

```java
try (Deflater deflater = new Deflater()) {          // AutoCloseable since Java 25
    deflater.setInput(input);
    deflater.finish();
    ...
}
HttpResponse<String> r = client.send(request,
        BodyHandlers.limiting(BodyHandlers.ofString(), 1_000));   // IOException above 1000 bytes
```

## Stable values (JEP 502, preview)

**What it is.** `StableValue<T>` holds a value that is set at most once (`orElseSet(supplier)`,
`trySet`, `setOrThrow`). The JVM treats the content like a `final` field (constant folding), but
you choose when it is computed. `StableValue.supplier`, `StableValue.list` and `StableValue.map`
give lazily computed, memoized suppliers and collections.

```java
private final StableValue<String> header = StableValue.of();
String header() { return header.orElseSet(() -> "== Quarterly report =="); } // computed once
```

**When to use it.** Lazy initialisation of expensive, immutable state (loggers, formatters,
caches keyed by a fixed set). **Common mistakes.** Expecting `trySet` to overwrite (first set
wins). In Java 26 this API is renamed to `LazyConstant` (JEP 526); see `java-26`.

## Structured concurrency (JEP 505, preview)

**What it is.** `StructuredTaskScope.open(joiner)` forks subtasks on virtual threads and joins
them together; if one fails, the others are cancelled; the scope cannot outlive its block.
Java 25 reshaped the API: scopes are opened with static `open(...)` factories and a `Joiner`
policy (`allSuccessfulOrThrow`, `anySuccessfulResultOrThrow`, `awaitAll`, or your own), and
`join()` returns the joiner's result. Timeouts come from `cf.withTimeout(...)`.

```java
try (var scope = StructuredTaskScope.open()) {
    Subtask<String> user = scope.fork(fetchUser);
    Subtask<Integer> orders = scope.fork(fetchOrders);
    scope.join();                     // throws FailedException if either failed
    return new Dashboard(user.get(), orders.get());
}
```

**Common mistakes.** Calling `subtask.get()` before `join()`. Forking from a thread other than the
owner. Forgetting that subtasks inherit scoped values (useful for trace ids).

## Primitive types in patterns (JEP 507, preview)

**What it is.** `instanceof` and `switch` work with primitive types: `if (i instanceof byte b)` is
true only when the int fits in a byte exactly; `switch` works on `long`, `float`, `double` and
`boolean`; record patterns convert components exactly.

```java
String asInt(double d) { return d instanceof int i ? "int " + i : "not an int"; } // 3.0 -> int 3
```

**Common mistakes.** Expecting rounding: `3.5 instanceof int` is false, and so is `-0.0`
(`negativeZeroIsNotAnExactInt`).

## PEM encodings (JEP 470, preview)

**What it is.** `PEMEncoder` and `PEMDecoder` (package `java.security`) convert keys,
certificates and CRLs to and from the text format `-----BEGIN PUBLIC KEY-----`; encrypted private
keys via `withEncryption(password)` / `withDecryption(password)`; unknown types decode to
`PEMRecord`.

```java
String pem = PEMEncoder.of().encodeToString(publicKey);
PublicKey back = PEMDecoder.of().decode(pem, PublicKey.class);
```

**Common mistakes.** Asking for the wrong class (`ClassCastException`). In Java 26 `PEMRecord` is
renamed `PEM` (JEP 524).

## Vector API (JEP 508, incubator)

`jdk.incubator.vector` expresses SIMD computations (`IntVector.fromArray`, `add`, `reduceLanes`)
that compile to vector instructions. The example adds and dot-multiplies `int` arrays with a scalar
tail loop for the leftover elements. The products need more than 32 bits, so `dot` widens the lanes to
`long` before it multiplies (`convertShape(VectorOperators.I2L, ...)`); `IntVector.mul` would drop the
high bits without a warning. Compile and run with `--add-modules jdk.incubator.vector` (already in the
pom); the JVM prints "WARNING: Using incubator modules".

## How to run

```bash
# use the JDK from .java-version (25)
export JAVA_HOME=/path/to/jdk-25
make test               # all three suites
make test-unit          # only @Tag("unit")
make test-integration   # only @Tag("integration")
make test-regression    # only @Tag("regression")
make golden             # rewrite tests/regression/golden/*.txt from the demos, then review the diff

# run one demo (preview demos need the same switches as the build)
mvn -q compile
java -cp target/classes com.tutorials.java25.flexibleconstructors.FlexibleConstructorsExample
java --enable-preview --add-modules jdk.incubator.vector -cp target/classes \
     com.tutorials.java25.preview.stablevalues.StableValuesExample
java samples/compact/Greeting.java        # a compact source file, no compile step
```

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/`. From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java25.compactsource.CompactSourceFilesExample   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make, with the JVM flags the test JVM gets from `pom.xml` (the Makefile's `JAVA_FLAGS`):

```bash
mvn -q compile && java --enable-preview --add-modules jdk.incubator.vector -cp target/classes \
     com.tutorials.java25.compactsource.CompactSourceFilesExample
```

`InstanceMainProgram` (in `compactsource`) has only an instance `main()`, so it is not in the
table and `make run-all` leaves it to `CompactSourceFilesExample`, which launches it. Launch it
yourself with `make run DEMO=com.tutorials.java25.compactsource.InstanceMainProgram`.

### Main class per feature

| Feature | Main class |
|---|---|
| AOT command-line ergonomics and AOT method profiling | `com.tutorials.java25.aotcache.AotCacheExample` |
| Compact source files and instance main methods, `java.lang.IO` | `com.tutorials.java25.compactsource.CompactSourceFilesExample` |
| Flexible constructor bodies (statements before `super(...)`) | `com.tutorials.java25.flexibleconstructors.FlexibleConstructorsExample` |
| `ForkJoinPool` is a `ScheduledExecutorService`, `submitWithTimeout` | `com.tutorials.java25.forkjoin.ForkJoinSchedulingExample` |
| `HttpResponse.BodyHandlers.limiting`, `HttpResponse.connectionLabel` | `com.tutorials.java25.httpclient.HttpClientApisExample` |
| `Reader.readAllAsString`, `Reader.readAllLines`, `CharSequence.getChars`, `stdin.encoding` | `com.tutorials.java25.ioapis.ReaderApisExample` |
| JFR method timing and tracing, CPU-time profiling, cooperative sampling | `com.tutorials.java25.jfr.MethodTimingExample` |
| Compact object headers; Generational Shenandoah | `com.tutorials.java25.jvmfeatures.JvmFeaturesExample` |
| Key Derivation Function API (`javax.crypto.KDF`, HKDF) | `com.tutorials.java25.kdf.KeyDerivationExample` |
| `Math.powExact`, `unsignedPowExact`, `unsignedMultiplyExact` | `com.tutorials.java25.mathapis.ExactArithmeticExample` |
| Module import declarations (`import module java.base;`) | `com.tutorials.java25.moduleimports.ModuleImportsExample` |
| PEM encodings of cryptographic objects | `com.tutorials.java25.preview.pem.PemExample` |
| Primitive types in patterns, `instanceof` and `switch` | `com.tutorials.java25.preview.primitivepatterns.PrimitivePatternsExample` |
| Stable values | `com.tutorials.java25.preview.stablevalues.StableValuesExample` |
| Structured concurrency | `com.tutorials.java25.preview.structuredconcurrency.StructuredConcurrencyExample` |
| Vector API | `com.tutorials.java25.preview.vectorapi.VectorApiExample` |
| Scoped values | `com.tutorials.java25.scopedvalues.ScopedValuesExample` |
| SHAKE128-256 / SHAKE256-512 `MessageDigest` algorithms | `com.tutorials.java25.securityapis.ShakeDigestExample` |
| `Deflater` / `Inflater` implement `AutoCloseable` | `com.tutorials.java25.zipapis.InflaterDeflaterExample` |

## Upgrading from Java 24

* **Compact source files**: if you used the preview, write `IO.println` (no static import any more)
  and drop `--enable-preview`; `IO` lives in `java.lang` now.
* **Scoped values**: final now, drop `--enable-preview`. The only change from the Java 24 preview
  is that `orElse(null)` is no longer allowed. (`callWhere` / `runWhere` were already removed in
  24; use `ScopedValue.where(key, value).call(...)` / `.run(...)`.)
* **Structured concurrency**: the API was redesigned (`StructuredTaskScope.open(Joiner)` instead
  of `new StructuredTaskScope.ShutdownOnFailure()`); preview code from 24 does not compile on 25.
* **KDF**: now final; drop `--enable-preview`.
* **AOT caches**: the two-step workflow from Java 24 still works; the one-step
  `-XX:AOTCacheOutput` is simpler.
* **Removed**: the 32-bit x86 port (JEP 503). The Security Manager stays permanently disabled
  (since 24); `-XX:-ZGenerational` stays ignored with a warning (both pinned in
  `BehaviourRegressionTest`).
* **Behaviour**: `new File("")` now behaves like the current directory in more methods
  (`emptyPathFileBehavesLikeTheCurrentDirectorySinceJava25`).

## Previews in this release

Stable values (JEP 502), structured concurrency (JEP 505, 5th preview), primitive patterns
(JEP 507, 3rd preview) and PEM encodings (JEP 470) need `--enable-preview`, and the Vector API needs
`--add-modules jdk.incubator.vector`. Class files compiled with `--enable-preview` run **only** on
JDK 25: that is why this folder pins its JDK in `.java-version`. The Java 26 folder shows how each of
these previews changed in the next release.
