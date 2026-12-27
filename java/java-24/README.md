# Java 24: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-24.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

> **Released:** 18 March 2025 · **LTS:** no (the last feature release before the Java 25 LTS)
> · **JDK for this folder:** 24 (see `.java-version`)

Java 24 has 24 JEPs, the most of any release since Java 9. For everyday code the big ones are
**stream gatherers** (custom intermediate operations), the **Class-File API** (read, write and
transform bytecode without ASM), **post-quantum cryptography** (ML-KEM and ML-DSA), and
**virtual threads that no longer pin inside `synchronized`**. The JVM gets **AOT class loading and
linking** (faster start-up) and experimental **compact object headers**. Java 24 also continues
"integrity by default": the **Security Manager is permanently disabled**, and `sun.misc.Unsafe`
memory access and JNI calls now print **warnings**. Seven language and library features are still
previews (scoped values, structured concurrency, KDF, primitive patterns, flexible constructor
bodies, module imports, simple source files), plus the Vector API incubator.

Every feature below has a package under `src/main/java/com/tutorials/java24` with a runnable
`demo`, unit tests in `tests/unit`, and a golden output in `tests/regression/golden`. Preview and
incubator code lives under `com.tutorials.java24.preview` and in the `preview` sub-packages of the
tests.

## Features

| Feature | JEP / API | Status | Package | Tests |
|---|---|---|---|---|
| Stream gatherers (`Stream.gather`, `Gatherers`) | JEP 485 | Standard | `gatherers` | `GatherersTest`, `PricingPipelineIntegrationTest`, `BehaviourRegressionTest` |
| Class-File API (`java.lang.classfile`) | JEP 484 | Standard | `classfile` | `ClassFileApiTest`, `PricingPipelineIntegrationTest` |
| ML-KEM key encapsulation (post-quantum) | JEP 496 | Standard | `postquantum` | `PostQuantumCryptoTest`, `PostQuantumHandshakeIntegrationTest` |
| ML-DSA signatures (post-quantum) | JEP 497 | Standard | `postquantum` | `PostQuantumCryptoTest`, `PostQuantumHandshakeIntegrationTest` |
| Virtual threads without pinning in `synchronized` | JEP 491 | Standard (JVM) | `virtualthreads` | `VirtualThreadsTest`, `JvmLaunchIntegrationTest` |
| Ahead-of-time class loading and linking | JEP 483 | JVM / tooling | `aotcache` | `ToolingUnitTest`, `JvmLaunchIntegrationTest` |
| Compact object headers | JEP 450 | JVM / tooling (experimental) | `jvmfeatures` | `JvmLaunchIntegrationTest` |
| ZGC: remove the non-generational mode | JEP 490 | Removal (JVM) | `jvmfeatures` | `JvmLaunchIntegrationTest`, `BehaviourRegressionTest` |
| Generational Shenandoah | JEP 404 | JVM / tooling (experimental) | `jvmfeatures` | `JvmLaunchIntegrationTest` |
| Permanently disable the Security Manager | JEP 486 | Removal | `securitymanager` | `SmallApisTest$SecurityManager`, `RuntimeRestrictionsIntegrationTest` |
| Warn upon use of memory-access methods in `sun.misc.Unsafe` | JEP 498 | Deprecation (runtime warning) | `unsafewarnings` | `SmallApisTest$MemorySegments`, `RuntimeRestrictionsIntegrationTest` |
| Prepare to restrict the use of JNI | JEP 472 | Runtime warning | `nativeaccess` | `ToolingUnitTest`, `RuntimeRestrictionsIntegrationTest` |
| `Reader.of(CharSequence)`, `Process.waitFor(Duration)` | API | Standard | `newapis` | `SmallApisTest$NewApis`, `BehaviourRegressionTest` |
| Key Derivation Function API | JEP 478 | Preview (1st) | `preview.kdf` | `KeyDerivationTest`, `SecureMessagingIntegrationTest` |
| Scoped values | JEP 487 | Preview (4th) | `preview.scopedvalues` | `ScopedValuesTest`, `ConcurrentLookupIntegrationTest` |
| Structured concurrency | JEP 499 | Preview (4th) | `preview.structuredconcurrency` | `StructuredConcurrencyTest`, `ConcurrentLookupIntegrationTest` |
| Primitive types in patterns, `instanceof` and `switch` | JEP 488 | Preview (2nd) | `preview.primitivepatterns` | `LanguagePreviewsTest$PrimitivePatterns` |
| Flexible constructor bodies | JEP 492 | Preview (3rd) | `preview.flexibleconstructors` | `LanguagePreviewsTest$FlexibleConstructors` |
| Module import declarations | JEP 494 | Preview (2nd) | `preview.moduleimports` + `samples/moduleimports` | `LanguagePreviewsTest$ModuleImports`, `SourceLaunchIntegrationTest` |
| Simple source files and instance main methods | JEP 495 | Preview (4th) | `preview.simplesourcefiles` + `samples/simple` | `SourceLaunchIntegrationTest` |
| Vector API | JEP 489 | Incubator (9th) | `preview.vectorapi` | `VectorApiTest` |
| Linking run-time images without JMODs (`jlink`) | JEP 493 | JVM / tooling, no code | – | – |
| Late barrier expansion for G1 | JEP 475 | JVM / tooling, no code | – | – |
| Remove the Windows 32-bit x86 port; deprecate the 32-bit x86 port | JEP 479, 501 | Removal / deprecation, no code | – | – |

## Stream gatherers (JEP 485)

**What it is.** `Stream.gather(Gatherer)` is a pluggable intermediate operation, as `collect` is a
pluggable terminal one. A gatherer has an optional state (initializer), an integrator that sees each
element and may push zero, one or many results downstream or stop the stream, an optional combiner
(for parallel streams) and an optional finisher (runs at the end). `java.util.stream.Gatherers`
ships five ready-made ones: `windowFixed`, `windowSliding`, `scan`, `fold`, `mapConcurrent`.

**The problem it solves.** Batching, sliding windows, running totals, "distinct by key", "take
until and including" were impossible or awkward with `map`/`filter`/`flatMap`, and people wrote
them with external mutable state or gave up on streams.

```java
List<List<Integer>> batches = orders.stream().gather(Gatherers.windowFixed(100)).toList();
List<Integer> runningTotals = values.stream().gather(Gatherers.scan(() -> 0, Integer::sum)).toList();
// up to 8 remote calls at once on virtual threads, results still in input order
List<String> names = ids.stream().gather(Gatherers.mapConcurrent(8, client::lookupName)).toList();

// a custom gatherer: keep the first element per key
static <T, K> Gatherer<T, ?, T> distinctBy(Function<? super T, ? extends K> key) {
    return Gatherer.<T, Set<K>, T>ofSequential(
            HashSet::new,                                            // state per stream
            Gatherer.Integrator.ofGreedy((seen, element, downstream) ->
                    !seen.add(key.apply(element)) || downstream.push(element)));
}
```

**When to use it.** Any stateful or order-aware step in a pipeline; `mapConcurrent` for I/O-bound
mapping with bounded concurrency. Chain gatherers with `andThen`.

**Common mistakes.** Ignoring the `boolean` that `downstream.push` returns (it says "stop, nobody
wants more"). Sharing state between streams instead of creating it in the initializer. Expecting
`windowFixed` to drop an incomplete last window (it keeps it). Using `mapConcurrent` for CPU-bound
work (use a parallel stream instead).

## Class-File API (JEP 484)

**What it is.** `java.lang.classfile.ClassFile` parses class files into immutable models
(`ClassModel`, `MethodModel`, ...), builds new ones with builders (`ClassBuilder`, `CodeBuilder`),
and transforms them (`ClassTransform`). It always supports the class-file version of the running JDK.

**The problem it solves.** Frameworks (and the JDK itself) depended on ASM, which must be updated
for every new class-file version; a framework built against an old ASM failed on a new JDK.

```java
byte[] bytes = ClassFile.of().build(ClassDesc.of("generated.Calculator"), cb -> cb
        .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL)
        .withMethodBody("add", MethodTypeDesc.of(CD_int, CD_int, CD_int),
                ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                code -> code.iload(0).iload(1).iadd().ireturn()));

byte[] trimmed = ClassFile.of().transformClass(ClassFile.of().parse(bytes),
        ClassTransform.dropping(e -> e instanceof MethodModel m && m.methodName().equalsString("greet")));
```

**When to use it.** Code generation (proxies, rule engines, mocking), bytecode analysis, build
plugins that post-process classes. `PricingPipelineIntegrationTest` generates a discount rule class
from configuration and calls it through a `MethodHandle`.

**Common mistakes.** Generating a class that does not verify (the builder computes stack maps, but
it cannot fix wrong instructions). Loading two classes of the same name in one class loader.

## Post-quantum cryptography: ML-KEM (JEP 496) and ML-DSA (JEP 497)

**What it is.** Implementations of the NIST standards FIPS 203 (ML-KEM, a key encapsulation
mechanism, used through `javax.crypto.KEM`) and FIPS 204 (ML-DSA, a signature scheme, used through
`java.security.Signature`). Parameter sets ML-KEM-512/768/1024 and ML-DSA-44/65/87; the defaults are
ML-KEM-768 and ML-DSA-65.

**The problem it solves.** A large quantum computer would break RSA, Diffie-Hellman and ECDSA.
Data recorded today could be decrypted later ("harvest now, decrypt later"), so key exchange must
move to quantum-resistant algorithms now.

```java
KeyPair receiver = KeyPairGenerator.getInstance("ML-KEM").generateKeyPair();
KEM.Encapsulated sent = KEM.getInstance("ML-KEM").newEncapsulator(receiver.getPublic()).encapsulate();
// send sent.encapsulation() (1088 bytes for ML-KEM-768); both sides now share a 32-byte key
SecretKey shared = KEM.getInstance("ML-KEM").newDecapsulator(receiver.getPrivate())
        .decapsulate(sent.encapsulation());

Signature signer = Signature.getInstance("ML-DSA");
signer.initSign(identity.getPrivate());
signer.update(message);
byte[] signature = signer.sign();   // 3309 bytes for ML-DSA-65
```

**When to use it.** New protocols, long-lived secrets, hybrid schemes next to classical algorithms.
`PostQuantumHandshakeIntegrationTest` signs an ephemeral ML-KEM key with ML-DSA, as a real handshake
would.

**Common mistakes.** Expecting decapsulation with the wrong private key to throw: ML-KEM uses
*implicit rejection* and returns a random-looking key, so the failure shows up later (e.g. a bad
AES-GCM tag). Underestimating sizes: keys, ciphertexts and signatures are kilobytes, not bytes.

## Virtual threads without pinning (JEP 491)

**What it is.** Since Java 21, a virtual thread that blocked inside a `synchronized` block or method
*pinned* its carrier (platform) thread: the carrier could not run other virtual threads. Java 24
re-implements monitors so a virtual thread can unmount while holding or waiting for a monitor.

**The problem it solves.** Libraries full of `synchronized` (JDBC drivers, caches, logging) could
starve the small carrier pool, so teams rewrote code with `ReentrantLock` just for virtual threads.

```java
synchronized (monitor) {
    Thread.sleep(200);   // Java 24: the carrier is released while this virtual thread sleeps
}
```

The demo proves it in a child JVM with **one** carrier thread
(`-Djdk.virtualThreadScheduler.parallelism=1`): 16 threads sleeping 200 ms inside their own monitors
finish in about 200 ms instead of 3200 ms.

**Common mistakes.** Thinking `synchronized` is now free: contention is still contention. Native
frames (JNI) and class initialisers can still pin; `-Djdk.tracePinnedThreads` was removed, use the
JFR event `jdk.VirtualThreadPinned`.

## AOT class loading and linking (JEP 483)

**What it is.** A training run records which classes the application loads; a second step
creates an *AOT cache* with those classes already loaded and linked; production runs map the cache
and start faster.

```bash
java -XX:AOTMode=record -XX:AOTConfiguration=app.aotconf -cp app.jar com.example.App   # 1. train
java -XX:AOTMode=create -XX:AOTConfiguration=app.aotconf -XX:AOTCache=app.aot -cp app.jar   # 2. create
java -XX:AOTCache=app.aot -cp app.jar com.example.App                                    # 3. run
```

`JvmLaunchIntegrationTest.threeStepAotCacheWorkflow` runs all three steps for real.

**Common mistakes.** The class path must contain only JAR files (with a directory of classes on it,
step 2 stops with "Cannot have non-empty directory in paths") and be the same in all steps; step 3
may only add entries at the end. With another class path the JVM prints a warning, "shared class
paths mismatch", and starts without the cache; a missing cache file is ignored without a word. Add
`-XX:AOTMode=on` in tests so an unusable cache fails the start instead. Java 25 simplifies this to one step (`-XX:AOTCacheOutput`).

## JVM changes: compact object headers (JEP 450), ZGC (JEP 490), generational Shenandoah (JEP 404)

* **Compact object headers** shrink object headers from 12 to 8 bytes on 64-bit JVMs. Experimental:
  `-XX:+UnlockExperimentalVMOptions -XX:+UseCompactObjectHeaders` (product in Java 25).
* **ZGC is generational only.** `-XX:-ZGenerational` is ignored with a warning
  ("Ignoring option ZGenerational; support was removed").
* **Generational Shenandoah** is experimental:
  `-XX:+UnlockExperimentalVMOptions -XX:+UseShenandoahGC -XX:ShenandoahGCMode=generational`
  (not every vendor's JDK contains Shenandoah; the test checks first).

The `jvmfeatures` package checks these by launching `java -XX:+PrintFlagsFinal -version` in a child
JVM and reading the final flag values.

## Integrity by default: Security Manager (JEP 486), `Unsafe` (JEP 498), JNI (JEP 472)

* **Security Manager.** `System.setSecurityManager` throws `UnsupportedOperationException`, and
  `-Djava.security.manager=allow` (or `-Djava.security.manager`) stops the JVM at start-up with
  "Enabling a Security Manager is not supported". The API still compiles (deprecated for removal).
* **`sun.misc.Unsafe` memory access** (`allocateMemory`, `getLong`, `putLong`, ...) prints a one-time
  warning. `--sun-misc-unsafe-memory-access=allow|warn|debug|deny` controls it. The replacement is the
  Foreign Function & Memory API (`Arena`, `MemorySegment`), which is bounds-checked.
* **JNI.** `System.loadLibrary` and friends print "WARNING: A restricted method in java.lang.System
  has been called" unless native access is enabled with `--enable-native-access=ALL-UNNAMED` (or the
  module name, or `Enable-Native-Access` in the JAR manifest). `--illegal-native-access=deny` makes the
  call throw `IllegalCallerException`.

```java
try (Arena arena = Arena.ofConfined()) {                 // instead of Unsafe.allocateMemory
    MemorySegment segment = arena.allocate(ValueLayout.JAVA_LONG);
    segment.set(ValueLayout.JAVA_LONG, 0, 42L);
}                                                        // freed here, no leaks, no crashes
```

**Common mistakes.** Ignoring the warnings: a future release turns them into errors. Run your test
suite with `--sun-misc-unsafe-memory-access=deny` and `--illegal-native-access=deny` to find the
code (often a dependency) that still needs migrating.

## Small API additions

* **`Reader.of(CharSequence)`**: a `Reader` over a `String`/`StringBuilder` without copying
  (`StringReader` only takes a `String`). It supports `mark`/`reset` and throws `IOException` after
  `close()`.
* **`Process.waitFor(Duration)`**: the `Duration` overload of `waitFor(long, TimeUnit)`.

## Key Derivation Function API (JEP 478, preview)

`javax.crypto.KDF` with HKDF (`HKDF-SHA256/384/512`), described by `HKDFParameterSpec`
(`ofExtract().addIKM(..).addSalt(..).thenExpand(info, length)`, `expandOnly(prk, info, length)`).
It turns a shared secret (for example from ML-KEM) into purpose-bound keys.

```java
SecretKey aes = KDF.getInstance("HKDF-SHA256").deriveKey("AES",
        HKDFParameterSpec.ofExtract().addIKM(sharedSecret).addSalt(salt).thenExpand(info, 32));
```

Standard in Java 25 (JEP 510) without API changes. Mistake to avoid: more than 255 × hash-length
output bytes (`InvalidAlgorithmParameterException`).

## Scoped values (JEP 487, preview)

An immutable, call-bounded alternative to `ThreadLocal`:
`ScopedValue.where(KEY, value).run(...)` / `.call(...)`; inside, `KEY.get()`. New in this fourth
preview: the static shortcuts `runWhere` and `callWhere` were removed (`getWhere` had already gone in
Java 23), so `where(...)` is the only way to bind a value. Java 24 still accepts `orElse(null)`; Java 25 (final, JEP 506) does not.

## Structured concurrency (JEP 499, preview)

Subtasks forked in a `StructuredTaskScope` run in virtual threads and cannot outlive the `try`
block; failure handling is a policy. Java 24 still has the original API (Java 25 replaced it with
`StructuredTaskScope.open(Joiner)`):

```java
try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
    Subtask<String> user = scope.fork(() -> fetchUser(id));
    Subtask<Integer> orders = scope.fork(() -> countOrders(id));
    scope.join().throwIfFailed();          // ExecutionException with the first failure
    return new Dashboard(user.get(), orders.get());
}
```

`ShutdownOnSuccess` returns the first successful result (`result()`), `joinUntil(Instant)` adds a
deadline, and subclassing with `handleComplete` gives custom policies. Mistakes: calling
`subtask.get()` before `join()` (`IllegalStateException`); forgetting `throwIfFailed()`.

## Primitive patterns (JEP 488), flexible constructor bodies (JEP 492), module imports (JEP 494) – previews

* **Primitive types in patterns**: `if (i instanceof byte b)` matches only when the value fits
  exactly; `switch` on `long`, `double`, `boolean`. (`3.0 instanceof int` is true, `3.5` and `-0.0`
  are not.)
* **Flexible constructor bodies**: statements before `super(...)`, e.g. validation or assigning the
  subclass's own fields so an overridden method called by the superclass constructor sees them.
* **Module imports**: `import module java.base;` imports every exported package of a module. New in
  this second preview: `import module java.se;` works, and an on-demand import such as
  `import java.util.*;` shadows module imports (see `samples/moduleimports/ResolvedOnDemand.java`).
  Two module imports exporting the same simple name (`java.util.List`, `java.awt.List`) are
  ambiguous; a single-type import resolves it.

All three are in `LanguagePreviewsTest`; module imports and flexible constructor bodies became
standard in Java 25.

## Simple source files and instance main methods (JEP 495, preview)

A file without a class declaration (`samples/simple/Greeting.java`) becomes an implicit final
class; `void main()` may be an instance method without parameters. In Java 24 such a file
automatically imports `java.base` and statically imports `java.io.IO`, so `println("Hi")` works
unqualified:

```java
void main() {
    println("Hello, " + "simple source file!");   // java.io.IO.println, preview in 24
}
```

If a class has several `main` methods, `main(String[])` wins over `main()`; static or instance,
declared or inherited makes no difference
(`SourceLaunchIntegrationTest.mainWithArgumentsWinsOverMainWithoutStaticOrNot`).

Run it with `java --enable-preview --source 24 samples/simple/Greeting.java`. Java 25 finalised the
feature (JEP 512) but moved `IO` to `java.lang` and dropped the static import: write `IO.println`.

## Vector API (JEP 489, incubator)

`jdk.incubator.vector` (`IntVector`, `VectorSpecies`, masks) expresses SIMD computations; the example
adds and dot-multiplies `int` arrays, with a mask or a scalar loop for the tail. Needs
`--add-modules jdk.incubator.vector` (set in the pom) and prints "WARNING: Using incubator modules".

**Common mistakes.** `IntVector.mul` keeps only the low 32 bits of each product, like `int * int`, and
nothing warns you. A dot product that multiplies `int` lanes and adds the result to a `long` is wrong as
soon as one product passes 2,147,483,647, and only for arrays long enough to reach the vector loop. `dot`
therefore widens the lanes to `long` first (`convertShape(VectorOperators.I2L, ...)`): one vector of ints
becomes two vectors of longs, so each multiply handles half as many elements. Test vector code with
large values and with lengths below, at and above the lane count, not only with small numbers.

## How to run

```bash
# use the JDK from .java-version (24)
export JAVA_HOME=/path/to/jdk-24
make test               # all three suites
make test-unit          # only @Tag("unit")
make test-integration   # only @Tag("integration")
make test-regression    # only @Tag("regression")
make golden             # rewrite tests/regression/golden/*.txt from the demos, then review the diff

# run one demo
mvn -q compile
java -cp target/classes com.tutorials.java24.gatherers.GatherersExample
java --enable-preview --add-modules jdk.incubator.vector -cp target/classes \
     com.tutorials.java24.preview.structuredconcurrency.StructuredConcurrencyExample
java --enable-preview --source 24 samples/simple/Greeting.java

# no JDK 24? check only the standard features on a newer JDK with the Java 24 API:
JAVA_HOME=/path/to/jdk-25 mvn test -Pno-preview -Dmaven.compiler.release=24
```

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/`. From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java24.gatherers.GatherersExample   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make, with the JVM flags the test JVM gets from `pom.xml` (the Makefile's `JAVA_FLAGS`):

```bash
mvn -q compile && java --enable-preview --add-modules jdk.incubator.vector -cp target/classes \
     com.tutorials.java24.gatherers.GatherersExample
```

`InstanceMainProgram` (in `preview.simplesourcefiles`) has only an instance `main()`, so it is not
in the table and `make run-all` leaves it to `SimpleSourceFilesExample`, which launches it. Launch
it yourself with
`make run DEMO=com.tutorials.java24.preview.simplesourcefiles.InstanceMainProgram`.

### Main class per feature

| Feature | Main class |
|---|---|
| Ahead-of-time class loading and linking | `com.tutorials.java24.aotcache.AotCacheExample` |
| Class-File API (`java.lang.classfile`) | `com.tutorials.java24.classfile.ClassFileApiExample` |
| Stream gatherers (`Stream.gather`, `Gatherers`) | `com.tutorials.java24.gatherers.GatherersExample` |
| Compact object headers; ZGC: remove the non-generational mode; Generational Shenandoah | `com.tutorials.java24.jvmfeatures.JvmFeaturesExample` |
| Prepare to restrict the use of JNI | `com.tutorials.java24.nativeaccess.NativeAccessExample` |
| `Reader.of(CharSequence)`, `Process.waitFor(Duration)` | `com.tutorials.java24.newapis.NewApisExample` |
| ML-KEM key encapsulation and ML-DSA signatures (post-quantum) | `com.tutorials.java24.postquantum.PostQuantumCryptoExample` |
| Flexible constructor bodies | `com.tutorials.java24.preview.flexibleconstructors.FlexibleConstructorsExample` |
| Key Derivation Function API | `com.tutorials.java24.preview.kdf.KeyDerivationExample` |
| Module import declarations | `com.tutorials.java24.preview.moduleimports.ModuleImportsExample` |
| Primitive types in patterns, `instanceof` and `switch` | `com.tutorials.java24.preview.primitivepatterns.PrimitivePatternsExample` |
| Scoped values | `com.tutorials.java24.preview.scopedvalues.ScopedValuesExample` |
| Simple source files and instance main methods | `com.tutorials.java24.preview.simplesourcefiles.SimpleSourceFilesExample` |
| Structured concurrency | `com.tutorials.java24.preview.structuredconcurrency.StructuredConcurrencyExample` |
| Vector API | `com.tutorials.java24.preview.vectorapi.VectorApiExample` |
| Permanently disable the Security Manager | `com.tutorials.java24.securitymanager.SecurityManagerExample` |
| Warn upon use of memory-access methods in `sun.misc.Unsafe` | `com.tutorials.java24.unsafewarnings.UnsafeMemoryAccessExample` |
| Virtual threads without pinning in `synchronized` | `com.tutorials.java24.virtualthreads.SynchronizedVirtualThreadsExample` |

## Upgrading from Java 23

* **Security Manager**: any code that calls `System.setSecurityManager`, or a launch script with
  `-Djava.security.manager`, now fails. Remove it; there is no replacement inside the JVM (use OS
  containers or process isolation).
* **Warnings at run time**: `sun.misc.Unsafe` memory methods and JNI `loadLibrary` print warnings.
  Upgrade the libraries that cause them or add `--enable-native-access` where native code is intended.
* **ZGC**: `-XX:-ZGenerational` and `-XX:+ZGenerational` are obsolete; ZGC is always generational.
* **Virtual threads**: no code change needed, but `synchronized` no longer has to be replaced by
  `ReentrantLock` for virtual-thread friendliness. `-Djdk.tracePinnedThreads` is gone.
* **Gatherers and Class-File API** are final: drop `--enable-preview` for them.
* **Scoped values**: `ScopedValue.runWhere` and `callWhere` were removed; write
  `ScopedValue.where(key, value).run(...)` / `.call(...)`.
* **TLS**: the `TLS_RSA_*` cipher suites (RSA key exchange, no forward secrecy) are disabled by
  default through `jdk.tls.disabledAlgorithms`; a peer that offers nothing else can no longer connect.
* **Locale data**: Unicode 16 and CLDR 46; formatted dates and numbers can differ from Java 23.
* **Removed**: the Windows 32-bit x86 port (JEP 479); the Linux 32-bit x86 port is deprecated for
  removal (JEP 501).

## Previews in this release

KDF (JEP 478), scoped values (JEP 487), structured concurrency (JEP 499), primitive patterns
(JEP 488), flexible constructor bodies (JEP 492), module imports (JEP 494) and simple source files
(JEP 495) need `--enable-preview`; the Vector API needs `--add-modules jdk.incubator.vector`. Class
files compiled with `--enable-preview` run **only** on JDK 24, which is why this folder pins its JDK.
The `no-preview` Maven profile skips every `preview` package so the standard features can be checked
on a newer JDK.
