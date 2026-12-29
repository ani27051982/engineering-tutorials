# Java 26: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-26.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

> **Released:** 17 March 2026 · **LTS:** no (the next LTS after Java 25 is planned for Java 29)
> · **JDK for this folder:** 26 (see `.java-version`)

Java 26 is a feature release six months after the Java 25 LTS. It has no new standard language
feature; instead it tightens the platform and adds protocol support. Reflection that overwrites
`final` fields now prints a warning (the first step of "integrity by default" for finals), the
Applet API is finally removed, the HTTP client can speak HTTP/3, and AOT caches now help ZGC
users too. Small additions include `Duration.MIN`/`MAX`, saturating `Instant` arithmetic,
time-ordered version 7 UUIDs, `Process.close()`, a `ByteOrder` enum and the `HPKE` cipher.
Lazy constants (the successor of Java 25's stable values), PEM encodings, structured
concurrency and primitive patterns continue as previews, each with visible API changes.

Every feature below has a package under `src/main/java/com/tutorials/java26` with a runnable
`demo`, unit tests in `tests/unit`, and a golden output in `tests/regression/golden`. Preview and
incubator code lives under `com.tutorials.java26.preview` and in the `preview` sub-packages of
the tests, so it is easy to see what is not final yet.

## Features

| Feature | JEP / API | Status | Package | Tests |
|---|---|---|---|---|
| Prepare to make final mean final (warn on reflective mutation of `final` fields) | JEP 500 | Standard (runtime behaviour) | `finalfields` | `FinalFieldsAndRemovalsTest$FinalFields`, `JvmLaunchIntegrationTest`, `GoldenOutputTest` |
| Remove the Applet API | JEP 504 | Removal | `removals` | `FinalFieldsAndRemovalsTest$Removals`, `BehaviourRegressionTest` |
| `Thread.stop()` and `MulticastSocket.setTTL/getTTL` removed | API | Removal | `removals` | `FinalFieldsAndRemovalsTest$Removals`, `BehaviourRegressionTest` |
| Ahead-of-time object caching with any GC | JEP 516 | JVM / tooling | `aotcache` | `ToolingAndHttpUnitTest$AotCache`, `JvmLaunchIntegrationTest` |
| HTTP/3 for the HTTP Client API | JEP 517 | Standard | `http3` | `ToolingAndHttpUnitTest$Http3`, `HttpClientIntegrationTest` |
| `HttpRequest.BodyPublishers.ofFileChannel` (upload a file region) | API | Standard | `http3` | `HttpClientIntegrationTest` |
| Hybrid Public Key Encryption, `Cipher.getInstance("HPKE")` | API (RFC 9180) | Standard | `hpke` | `HpkeTest`, `SecureTransferIntegrationTest` |
| `Duration.MIN`/`MAX`, `Instant.plusSaturating`, `UUID.ofEpochMillis`, `Process.close()`, `ByteOrder` enum, `MemoryMXBean.getTotalGcCpuTime()` | API | Standard | `newapis` | `NewApisTest`, `BehaviourRegressionTest` |
| G1 GC: improve throughput by reducing synchronization | JEP 522 | JVM, no code | – | – |
| Lazy constants | JEP 526 | Preview (2nd) | `preview.lazyconstants` | `LazyConstantsTest`, `PreviewBehaviourRegressionTest` |
| PEM encodings of cryptographic objects | JEP 524 | Preview (2nd) | `preview.pem` | `PemAndVectorTest$Pem`, `SecureTransferIntegrationTest` |
| Structured concurrency | JEP 525 | Preview (6th) | `preview.structuredconcurrency` | `StructuredConcurrencyTest`, `ConcurrentFetchIntegrationTest`, `PreviewBehaviourRegressionTest` |
| Primitive types in patterns, `instanceof` and `switch` | JEP 530 | Preview (4th) | `preview.primitivepatterns` | `PrimitivePatternsTest` |
| Vector API | JEP 529 | Incubator (11th) | `preview.vectorapi` | `PemAndVectorTest$Vector` |

## Prepare to make final mean final (JEP 500)

**What it is.** Overwriting a `final` instance field through deep reflection
(`field.setAccessible(true); field.set(obj, value)`) still works in Java 26, but the first time
code in a module does it, the JVM prints:

```
WARNING: Final field mode in class ...Settings has been mutated reflectively by class ... in unnamed module ...
WARNING: Use --enable-final-field-mutation=ALL-UNNAMED to avoid a warning
WARNING: Mutating final fields will be blocked in a future release unless final field mutation is enabled
```

Two new launcher options control it:

| Option | Effect |
|---|---|
| `--enable-final-field-mutation=ALL-UNNAMED` (or a list of modules) | that code may mutate finals, no warning; also the `Enable-Final-Field-Mutation` JAR manifest attribute |
| `--illegal-final-field-mutation=allow` | old behaviour, silent |
| `--illegal-final-field-mutation=warn` | default in Java 26 |
| `--illegal-final-field-mutation=debug` | warning plus a stack trace for every mutation |
| `--illegal-final-field-mutation=deny` | `Field.set` throws `IllegalAccessException` (the future default) |

The JFR event `jdk.FinalFieldMutation` records each mutation, so you can find the culprits in
production.

**The problem it solves.** `final` should mean "assigned once", but since Java 5 any code with
`setAccessible(true)` could change it later. Neither readers nor the JIT can trust a final
field, so the JVM cannot constant-fold them. This is the same migration the JDK already did for
`sun.misc.Unsafe` memory access and for JNI: warn now, deny later, let applications opt in.

```java
Field field = Settings.class.getDeclaredField("mode");
field.setAccessible(true);
field.set(settings, "unsafe");   // Java 26: works, prints the warning once per module
```

**When to use it.** Run your tests on Java 26 and read stderr. If a library (a serializer, a DI
container, a mocking tool) triggers the warning, upgrade it or add the option for its module
only. In your own code, create a new object or make the field non-final on purpose.

**Common mistakes.** Adding `--enable-final-field-mutation=ALL-UNNAMED` globally and forgetting
it; it hides the next library that does the same. Expecting record fields or `static final`
fields to be writable: they never were (the demo shows `IllegalAccessException` for a record).
Deserialization through `ObjectInputStream` is not affected; it does not go through `Field.set`.

## Removals: Applet API (JEP 504), `Thread.stop`, `MulticastSocket` TTL

**What it is.** `java.applet.Applet`, `AppletContext`, `AppletStub`, `AudioClip`,
`javax.swing.JApplet` and `java.beans.AppletInitializer` are gone; the rest of `java.desktop`
(AWT, Swing, Java 2D) stays. `Thread.stop()` (which had thrown `UnsupportedOperationException`
since Java 20) is removed, as are `MulticastSocket.setTTL/getTTL` (use `setTimeToLive`).

**The problem it solves.** Browsers dropped Java plug-ins years ago; the API was deprecated in
Java 9 and for removal in 17. Removing dead API shrinks the platform and its attack surface.

```java
Class.forName("java.applet.Applet", false, ClassLoader.getPlatformClassLoader());
// Java 26: ClassNotFoundException
```

**When to use it / common mistakes.** If old code still `extends Applet`, turn it into a
`JFrame`/`JPanel` application. Code that only *references* these classes through reflection
fails at run time, not at compile time; grep for `java.applet` and `Thread.stop`. The demo uses
`Class.forName(name, false, ...)` so it checks existence without initialising anything.

## Ahead-of-time object caching with any GC (JEP 516)

**What it is.** The AOT cache (JEP 483 in Java 24, one-step training with JEP 514 in Java 25)
also stores Java objects created at start-up. Until Java 25 they were stored as G1-shaped memory
and could not be used with ZGC. Java 26 adds a GC-neutral "streamable" format that a background
thread loads object by object into any heap. The JVM picks the format automatically: training
with ZGC, with `-XX:-UseCompressedOops`, or with a heap over 32 GB writes the streamable form.
The cache still records the compressed-oops setting, and a run with a different one refuses it.
ZGC never uses compressed oops, so a G1 training run for a ZGC service adds `-XX:-UseCompressedOops`.

```bash
java -XX:+UseZGC -XX:AOTCacheOutput=app.aot -cp app.jar App   # train (one step)
java -XX:+UseZGC -XX:AOTCache=app.aot      -cp app.jar App    # production
# force the streamable form while training with G1:
java -XX:+UnlockDiagnosticVMOptions -XX:+AOTStreamableObjects -XX:AOTCacheOutput=app.aot -cp app.jar App
```

**The problem it solves.** Low-latency services that use ZGC lost part of the start-up and
warm-up gain of Project Leyden. Now one cache format works whatever collector production uses.

**When to use it.** Any service that restarts often (containers, autoscaling, serverless) and
can run a representative training run in its build.

**Common mistakes.** Directories of classes on the class path (the training run then stops and writes
no cache; use JARs), a different class path or JDK build between training and production, and
forgetting `-XX:AOTMode=on` in tests: without it the JVM only prints that it cannot use the cache and
starts without it. The integration test also checks `-Xlog:aot` for
"Opened AOT cache".

## HTTP/3 for the HTTP Client API (JEP 517)

**What it is.** `java.net.http.HttpClient` can use HTTP/3, which runs over QUIC (UDP) instead of
TCP. It is opt-in; HTTP/2 stays the default.

```java
HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_3).build();
HttpRequest request = HttpRequest.newBuilder(uri)
        .version(HttpClient.Version.HTTP_3)
        .setOption(HttpOption.H3_DISCOVERY, Http3DiscoveryMode.ALT_SVC)
        .build();
HttpResponse<String> response = client.send(request, BodyHandlers.ofString());
response.version();   // HTTP_3, or HTTP_2 / HTTP_1_1 after a fallback
```

`HttpOption.H3_DISCOVERY` decides how the client learns that a server speaks HTTP/3:
`ANY` (try QUIC and TCP at once, use what connects first), `ALT_SVC` (switch only after the
server advertised `h3` in an `Alt-Svc` header) or `HTTP_3_URI_ONLY` (HTTP/3 or fail).
Also new: `BodyPublishers.ofFileChannel(channel, offset, length)` sends one region of a file,
handy for chunked or parallel uploads, and the request timeout now also covers the body.

**The problem it solves.** HTTP/3 avoids TCP head-of-line blocking, connects faster and
survives network changes; many large sites already prefer it.

**When to use it.** Clients talking to CDNs and large public APIs over unreliable networks.
Keep HTTP/2 for internal traffic unless you measured a gain (UDP may be blocked by firewalls).

**Common mistakes.** Expecting HTTP/3 for an `http://` URI: HTTP/3 always uses TLS, so the
client falls back (the demo shows `HTTP_1_1` against a local plain-HTTP server). Using
`HTTP_3_URI_ONLY` for servers that only advertise HTTP/3 on another port.

## Hybrid Public Key Encryption (`Cipher` "HPKE", RFC 9180)

**What it is.** A standard recipe for encrypting data to a public key: a KEM creates a one-time
shared secret plus an "encapsulation", a KDF derives a key bound to context ("info"), and an
AEAD encrypts. In Java it is a normal `Cipher` configured with `HPKEParameterSpec`.

```java
HPKEParameterSpec suite = HPKEParameterSpec.of(
        HPKEParameterSpec.KEM_DHKEM_X25519_HKDF_SHA256,
        HPKEParameterSpec.KDF_HKDF_SHA256,
        HPKEParameterSpec.AEAD_AES_128_GCM);
Cipher sender = Cipher.getInstance("HPKE");
sender.init(Cipher.ENCRYPT_MODE, recipientPublicKey, suite.withInfo(info));
byte[] enc = sender.getIV();                 // send this along with the ciphertext
byte[] ciphertext = sender.doFinal(message);

Cipher receiver = Cipher.getInstance("HPKE");
receiver.init(Cipher.DECRYPT_MODE, recipientPrivateKey, suite.withInfo(info).withEncapsulation(enc));
byte[] plain = receiver.doFinal(ciphertext);
```

**The problem it solves.** Hand-made "ECDH + KDF + AES" combinations are easy to get subtly
wrong (nonce reuse, missing context binding). HPKE is the vetted version used by TLS Encrypted
Client Hello, MLS and Oblivious HTTP.

**Common mistakes.** Forgetting to transmit the encapsulation (`getIV()`); using different
`info` on the two sides (the AEAD tag check fails); opening several messages in another order than
they were sealed. One initialised `Cipher` may seal many messages, each `doFinal` with the next nonce
of a counter, so the receiver has to open them with one `Cipher` in the same order.

## Small API additions

| API | Use |
|---|---|
| `Duration.MIN`, `Duration.MAX` | "no limit" defaults without magic numbers |
| `Instant.plusSaturating(Duration)` | deadlines that clamp to `Instant.MAX`/`MIN` instead of throwing |
| `UUID.ofEpochMillis(long)` | version 7 UUIDs: millisecond timestamp in the top 48 bits, then random; they sort by time, which keeps database indexes compact |
| `Process.close()` (`Process` is `Closeable`) | `try (Process p = pb.start()) { ... }` closes its pipes, then waits until the process has ended; it kills it only if the waiting thread is interrupted |
| `ByteOrder` is an `enum` | `switch (order) { case BIG_ENDIAN -> ...; case LITTLE_ENDIAN -> ...; }` |
| `MemoryMXBean.getTotalGcCpuTime()` | CPU nanoseconds spent in GC (or -1), to watch GC overhead |

Common mistake with v7 UUIDs: they reveal their creation time, so do not use them where that is
secret.

## G1 throughput (JEP 522), JVM only, no code

G1's write barrier got simpler and cheaper by reducing synchronization between application and
GC threads. Applications get more throughput with no change; there is nothing to call, so this
folder has no example for it.

## Lazy constants (JEP 526, preview)

**What it is.** `LazyConstant.of(supplier)` holds a value computed on first `get()`, at most once
even under races, and then treated by the JVM like a `final` field (constant folding).
`List.ofLazy(size, i -> ...)` and `Map.ofLazy(keys, k -> ...)` make lazy, unmodifiable
collections. `isInitialized()` and `orElse(other)` look without computing.

```java
private final LazyConstant<Config> config = LazyConstant.of(this::loadConfig);
Config c = config.get();                         // loads once
List<Integer> squares = List.ofLazy(1000, i -> i * i);
```

**The problem it solves.** `static final` is eager (slow start-up), double-checked locking is
easy to get wrong and never constant-folded, and holder classes cost a class per field.

**Changes from Java 25 (stable values).** `StableValue` became `LazyConstant`; the computing
function is given up front; `trySet`, `setOrThrow` and `orElseSet` are gone; the collection
factories are `List.ofLazy` and `Map.ofLazy`. In Java 26 a supplier that throws leaves the
constant uninitialised (the next `get()` tries again), and a supplier returning `null` throws
`NullPointerException`.

**Common mistakes.** Storing `null` (wrap it in `Optional`); expecting `Map.ofLazy` to accept
new keys (the key set is fixed); recursive initialisation (it throws).

## PEM encodings (JEP 524, preview)

`PEMEncoder.of().encodeToString(key)` and `PEMDecoder.of().decode(text, PublicKey.class)` turn
keys, certificates and CRLs into PEM text and back; `withEncryption`/`withDecryption` handle
password-protected private keys. **Changes from Java 25:** `PEMRecord` was renamed `PEM` (with a
`decode()` method that returns the Base64-decoded bytes), `decode(text, PEM.class)` gives the raw
block of any type, and `withEncryption` accepts a `KeyPair` too (Java 25: private keys only). As in
Java 25, a `KeyPair` encodes as one PKCS#8 v2 `PRIVATE KEY` block that also carries the public key. Compare PEM text line by line: the line separator is an encoder detail.

## Structured concurrency (JEP 525, preview)

Same model as Java 25 (`StructuredTaskScope.open(joiner)`, `fork`, `join`), with changes:
`Joiner.allSuccessfulOrThrow()` makes `join()` return a `List<T>` of results;
`anySuccessfulResultOrThrow()` was renamed `anySuccessfulOrThrow()`; `Joiner.onTimeout()` lets a
joiner return partial results instead of throwing `TimeoutException`; custom joiners override
`onComplete(Subtask<T>)` with their own type argument.

```java
try (var scope = StructuredTaskScope.open(new PartialResults(), cf -> cf.withTimeout(Duration.ofSeconds(1)))) {
    backends.forEach(scope::fork);
    return scope.join();      // what finished before the deadline
}
```

Common mistakes: calling `Subtask.get()` before `join()` (it throws), or letting a subtask escape
the `try` block. After a timeout, a subtask that is just finishing can still call `onComplete` while
`join()` reads `result()`, so `PartialResults` sorts a copy of its list; iterating over the
synchronized list itself can throw `ConcurrentModificationException`.

## Primitive types in patterns (JEP 530, preview)

`x instanceof byte b` matches only if the conversion is exact; `switch` works on `long`, `float`,
`double` and `boolean`; record patterns can use primitive types. The fourth preview tightens the
compiler's checks (unconditional exactness and dominance of primitive patterns); the demo code is
unchanged from Java 25.

## Vector API (JEP 529, incubator)

The eleventh incubator round has no API change that this tutorial uses: `IntVector` arithmetic
with a mask or a scalar loop for the tail, compiled to SIMD instructions where the CPU has them. The
products of the dot product need more than 32 bits, so `dot` widens the lanes to `long` before it
multiplies (`convertShape(VectorOperators.I2L, ...)`); `IntVector.mul` would drop the high bits without
a warning. It will stay an incubator until Project Valhalla's value classes arrive.

## How to run

```bash
# use the JDK from .java-version (26)
export JAVA_HOME=/path/to/jdk-26
make test               # all three suites
make test-unit          # only @Tag("unit")
make test-integration   # only @Tag("integration")
make test-regression    # only @Tag("regression")
make golden             # rewrite tests/regression/golden/*.txt from the demos, then review the diff

# run one demo (preview demos need the same switches as the build)
mvn -q compile
java -cp target/classes com.tutorials.java26.finalfields.FinalFieldMutationExample
java --enable-preview --add-modules jdk.incubator.vector -cp target/classes \
     com.tutorials.java26.preview.lazyconstants.LazyConstantsExample

# only the standard features (no preview switches, preview packages excluded)
mvn -Pno-preview test
```

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/`. From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java26.finalfields.FinalFieldMutationExample   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make, with the JVM flags the test JVM gets from `pom.xml` (the Makefile's `JAVA_FLAGS`):

```bash
mvn -q compile && java --enable-preview --add-modules jdk.incubator.vector -cp target/classes \
     com.tutorials.java26.finalfields.FinalFieldMutationExample
```

### Main class per feature

| Feature | Main class |
|---|---|
| Ahead-of-time object caching with any GC | `com.tutorials.java26.aotcache.AotCacheAnyGcExample` |
| Prepare to make final mean final (warn on reflective mutation of `final` fields) | `com.tutorials.java26.finalfields.FinalFieldMutationExample` |
| Hybrid Public Key Encryption, `Cipher.getInstance("HPKE")` | `com.tutorials.java26.hpke.HpkeExample` |
| HTTP/3 for the HTTP Client API; `BodyPublishers.ofFileChannel` | `com.tutorials.java26.http3.Http3ClientExample` |
| Small API additions (`Duration.MIN`/`MAX`, `UUID.ofEpochMillis`, `Process.close()`, ...) | `com.tutorials.java26.newapis.NewApisExample` |
| Lazy constants | `com.tutorials.java26.preview.lazyconstants.LazyConstantsExample` |
| PEM encodings of cryptographic objects | `com.tutorials.java26.preview.pem.PemExample` |
| Primitive types in patterns, `instanceof` and `switch` | `com.tutorials.java26.preview.primitivepatterns.PrimitivePatternsExample` |
| Structured concurrency | `com.tutorials.java26.preview.structuredconcurrency.StructuredConcurrencyExample` |
| Vector API | `com.tutorials.java26.preview.vectorapi.VectorApiExample` |
| Remove the Applet API; `Thread.stop()` and `MulticastSocket.setTTL/getTTL` removed | `com.tutorials.java26.removals.RemovalsExample` |

## Upgrading from Java 25

- Run the tests and read stderr for "WARNING: Final field ... mutated reflectively". Fix or
  scope the option per module; plan for `deny` becoming the default.
- Remove uses of `java.applet`, `JApplet`, `Thread.stop()`, `MulticastSocket.setTTL/getTTL`;
  they no longer compile.
- Preview code from Java 25 needs edits: `StableValue` → `LazyConstant`, `PEMRecord` → `PEM`,
  `anySuccessfulResultOrThrow` → `anySuccessfulOrThrow`, and `allSuccessfulOrThrow().join()`
  now returns results, not a stream of subtasks.
- If you use ZGC with an AOT cache, retrain: the cache can now hold objects for ZGC too.
- Behaviour notes from the release notes: the default initial heap size is now the minimum heap
  size (start-up memory may be lower); `DecimalFormat` formats doubles with the same algorithm as
  `Double.toString`; the HTTP request timeout covers the body; Unicode 17 and CLDR 48.
- `jrunscript` and the SDP socket support were removed.

## Previews in this release

Preview APIs need `--enable-preview` at compile time and at run time; `pom.xml` passes it to
`javac`, to Surefire and to every child JVM the tests start. Lazy constants, PEM encodings,
structured concurrency and primitive patterns are previews; the Vector API is an incubator
module (`--add-modules jdk.incubator.vector`, which prints "WARNING: Using incubator modules").
Preview APIs change between releases (all four changed in Java 26), so keep preview code in its
own packages, as this folder does, and expect to edit it when you move to Java 27.
