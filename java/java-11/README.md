# Java 11: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-11.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

> **Released:** 25 September 2018 · **LTS:** yes (the first long-term-support release after Java 8)
> · **JDK for this folder:** 11 (see `.java-version`)

Java 11 is the release most teams moved to from Java 8. It has no big language change (the only
one is `var` in lambda parameters), but it turned the HTTP client into a standard API, added a lot
of small everyday helpers to `String`, `Files`, `Optional` and friends, let you run a `.java` file
without compiling it first, open-sourced Flight Recorder, and removed the Java EE and CORBA modules
(the reason many upgrades from 8 needed new Maven dependencies).

Every feature below has a package under `src/main/java/com/tutorials/java11` with a runnable
`demo`, unit tests in `tests/unit`, and a golden output in `tests/regression/golden`.

## Features

| Feature | JEP / API | Status | Package | Tests |
|---|---|---|---|---|
| HTTP Client | JEP 321, `java.net.http` | Standard | `httpclient` | `HttpClientExampleTest`, `SecureOrderServiceIntegrationTest`, `ConfigPipelineIntegrationTest` |
| `var` in lambda parameters | JEP 323 | Standard | `lambdavar` | `LambdaVarExampleTest` |
| New `String` methods (`isBlank`, `lines`, `strip*`, `repeat`), `Character.toString(int)` | API | Standard | `stringapi` | `StringApiExampleTest` |
| `Files.readString` / `writeString`, `Path.of` | API | Standard | `files` | `FilesExampleTest` |
| `Optional.isEmpty`, `Predicate.not`, `Collection.toArray(IntFunction)`, `Pattern.asMatchPredicate` | API | Standard | `functional` | `FunctionalAdditionsExampleTest` |
| Null streams, `InputStream.readNBytes(int)`, `ByteArrayOutputStream.writeBytes` | API | Standard | `iostreams` | `NullStreamsExampleTest` |
| Nest-based access control | JEP 181, `Class.getNestHost/getNestMembers/isNestmateOf` | Standard | `nestmates` | `NestmatesExampleTest` |
| `TimeUnit.convert(Duration)` | API | Standard | `timeunit` | `TimeUnitExampleTest` |
| Launch single-file source programs (`java Hello.java`, shebang scripts) | JEP 330 | Standard (launcher) | `sourcelaunch` + `samples/sourcelaunch` | `SourceLaunchIntegrationTest` |
| Curve25519/Curve448 key agreement, ChaCha20-Poly1305, TLS 1.3 | JEP 324, 329, 332 | Standard | `security` | `ModernCryptoExampleTest`, `SecureOrderServiceIntegrationTest` |
| Flight Recorder | JEP 328, `jdk.jfr` | JVM / tooling (with API) | `jfr` | `FlightRecorderExampleTest`, `JvmFeaturesIntegrationTest` |
| Unicode 10 | JEP 327 | Standard | `unicode` | `Unicode10ExampleTest` |
| Epsilon no-op GC | JEP 318 | JVM / tooling (experimental) | `jvm` + `samples/gc` | `JvmFeaturesIntegrationTest` |
| ZGC | JEP 333 | JVM / tooling (experimental) | `jvm` | `JvmFeaturesIntegrationTest` |
| Remove Java EE and CORBA modules | JEP 320 | Removal | `removals` | `RemovalsExampleTest` |
| Deprecate Nashorn, deprecate Pack200 | JEP 335, 336 | Deprecation | `removals` | `RemovalsExampleTest` |
| Dynamic class-file constants (`CONSTANT_Dynamic`) | JEP 309 | JVM / tooling, no code | – | – |
| Low-overhead heap profiling (JVMTI sampling) | JEP 331 | JVM / tooling, no code | – | – |
| Improve AArch64 intrinsics | JEP 315 | JVM / tooling, no code | – | – |

## HTTP Client (JEP 321)

**What it is.** `java.net.http.HttpClient`, `HttpRequest` and `HttpResponse`: a modern HTTP/1.1
and HTTP/2 client with synchronous (`send`) and asynchronous (`sendAsync`, returning a
`CompletableFuture`) calls, and WebSocket support. It was an incubator in Java 9 and 10.

**The problem it solves.** `HttpURLConnection` is blocking only, HTTP/1.1 only, and clumsy (casts,
streams, error streams). Most projects pulled in Apache HttpClient or OkHttp just to call a REST
API.

```java
HttpClient client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .build();                                       // build once, reuse everywhere
HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/hello?name=Ada"))
        .timeout(Duration.ofSeconds(10))
        .build();
HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
CompletableFuture<String> body = client.sendAsync(request, HttpResponse.BodyHandlers.ofString())
        .thenApply(HttpResponse::body);
```

**When to use it.** Any HTTP call from plain Java: REST clients, health checks, tests. Use
`sendAsync` to run many requests in parallel.

**Common mistakes.**
- Creating a new `HttpClient` per request: it owns a connection pool and threads; share one.
- Expecting an exception for 404 or 500: only network failures throw; check `statusCode()`.
- Forgetting the request `timeout`: `connectTimeout` covers connecting only.
- Trusting the request `timeout` to limit the whole call: until Java 26 it ends when the response
  headers arrive, so a server that stalls in the middle of the body blocks `send` for ever. Limit the
  whole call with `sendAsync(...).get(30, SECONDS)` (a regression test shows both).
- The default version is HTTP/2. Against an HTTP/1.1-only server the client falls back, but set
  `version(HTTP_1_1)` when you know the server, as the example does.

## `var` in lambda parameters (JEP 323)

**What it is.** `(var a, var b) -> a + b` is now legal and means the same as `(a, b) -> a + b`.

**The problem it solves.** Inferred lambda parameters cannot carry annotations or `final`. Before
Java 11 you had to spell out the full type to write `(@NotNull String s) -> ...`.

```java
Function<String, String> upper = (@NotNull final var word) -> word.toUpperCase(Locale.ROOT);
```

**When to use it.** Only when you need an annotation or `final` on a lambda parameter; otherwise
plain `(a, b)` is shorter.

**Common mistakes.** Mixing forms: `(var a, b)` and `(var a, String b)` do not compile, and a single
`var` parameter needs parentheses (`var s -> s` is an error). The unit tests compile these snippets
with `javax.tools` to prove it.

## New `String` methods

**What it is.** `isBlank()`, `lines()`, `strip()`, `stripLeading()`, `stripTrailing()`,
`repeat(int)`, and `Character.toString(int codePoint)`.

**The problem it solves.** `trim()` only removes characters up to U+0020, so text with an
em space keeps its padding. `strip` and `isBlank` use `Character.isWhitespace`,
which knows Unicode spaces. `lines()` splits on `\n`, `\r` and `\r\n` lazily; `repeat` replaces
hand-written loops.

```java
"\u2003 hello\t\u2003".strip();   // "hello"  (trim() would keep the EM SPACEs)
"a\nb\r\nc\n".lines().count();    // 3, no trailing empty line
"-".repeat(10);                   // "----------"
```

**When to use it.** Prefer `strip()` over `trim()` for user input; `lines()` for multi-line text.

**Common mistakes.** `trim()` and `strip()` differ in both directions: `trim()` also removes
control characters such as `\u0007` that `strip()` keeps. Neither removes a non-breaking space
(U+00A0), because `Character.isWhitespace` is false for it. `repeat(-1)` throws.

## `Files.readString` / `writeString`, `Path.of`

**What it is.** One-call text file I/O (UTF-8 by default, `Charset` overloads), and `Path.of`
as the interface-level replacement for `Paths.get`.

**The problem it solves.** `new String(Files.readAllBytes(p), UTF_8)` and friends.

```java
Files.writeString(path, "first line\n");
Files.writeString(path, "more\n", StandardOpenOption.APPEND);
String text = Files.readString(path);
```

**When to use it.** Config files, templates, test fixtures: anything that comfortably fits in
memory.

**Common mistakes.** `readString` is strict: undecodable bytes throw `MalformedInputException`
instead of turning into `?` or U+FFFD, so read Latin-1 files with an explicit charset. Do not use it
for huge files.

## `Optional.isEmpty`, `Predicate.not`, `toArray(IntFunction)`, `asMatchPredicate`

**What it is.** Small additions that remove negations and boilerplate from stream code.

```java
lines.stream().filter(Predicate.not(String::isBlank))...   // negate a method reference
if (user.nickname().isEmpty()) { ... }                      // instead of !isPresent()
String[] array = list.toArray(String[]::new);               // typed array from a generator
Pattern.compile("\\d+").asMatchPredicate().test("12a");     // false: whole-string match
```

**Common mistakes.** `asPredicate()` (Java 8) uses `find()` and matches anywhere in the string;
`asMatchPredicate()` uses `matches()`. Pick the one you mean.

## Null streams, `readNBytes(int)`, `writeBytes(byte[])`

**What it is.** `InputStream.nullInputStream()`, `OutputStream.nullOutputStream()`,
`Reader.nullReader()`, `Writer.nullWriter()`; `InputStream.readNBytes(int)` returning a new array;
`ByteArrayOutputStream.writeBytes(byte[])` without a checked exception.

**When to use it.** As "no input / discard output" defaults and in tests, instead of anonymous
subclasses.

**Common mistakes.** The null streams are not no-ops after `close()`: like real streams they throw
`IOException` when used after closing.

## Nest-based access control (JEP 181)

**What it is.** The JVM now knows that a top-level class and its nested classes form a *nest* whose
members may access each other's private members. Reflection gained `getNestHost()`,
`getNestMembers()` and `isNestmateOf()`.

**The problem it solves.** javac used to generate synthetic `access$000` bridge methods for every
private access between nested classes, and reflection refused such accesses even though the source
code compiled.

```java
// inside NestmatesExample.Inner:
Method secret = NestmatesExample.class.getDeclaredMethod("secret");
secret.invoke(new NestmatesExample());   // works without setAccessible since Java 11
```

**Common mistakes.** Nests only cover classes compiled together in one source file's nest; other
classes in the same package still cannot touch private members.

## `TimeUnit.convert(Duration)`

**What it is.** Converts a `java.time.Duration` into a count of a `TimeUnit`.

```java
long millis = TimeUnit.MILLISECONDS.convert(Duration.ofSeconds(2));   // 2000
executor.awaitTermination(millis, TimeUnit.MILLISECONDS);
```

**Common mistakes.** It truncates toward zero (1999 ms is 1 second) and saturates at
`Long.MAX_VALUE`/`Long.MIN_VALUE` instead of overflowing: convert to the finest unit you need.

## Launch single-file source-code programs (JEP 330)

**What it is.** `java Hello.java args...` compiles the file in memory and runs the first top-level
class's `main`. Files without a `.java` ending need `--source 11`, which enables shebang scripts:

```
#!/usr/bin/env -S java --source 11
public class Greet { public static void main(String[] a) { ... } }
```

See `samples/sourcelaunch/Hello.java` and `samples/sourcelaunch/greet`; the integration tests launch
both with the same JDK.

**When to use it.** Small tools, scripts, teaching, trying something out.

**Common mistakes.** Only one source file: it cannot use classes from other `.java` files
(compiled jars on `--class-path` are fine). No `.class` files are written. A compile error stops
the launch with exit code 1.

## Curve25519/Curve448, ChaCha20-Poly1305, TLS 1.3 (JEP 324, 329, 332)

**What it is.** New algorithm names in the existing JCA APIs: `"X25519"`/`"X448"` for
`KeyPairGenerator` and `KeyAgreement`, `"ChaCha20-Poly1305"` for `Cipher` (AEAD, 256-bit key,
12-byte nonce), and TLS 1.3 in JSSE, enabled by default.

```java
Cipher cipher = Cipher.getInstance("ChaCha20-Poly1305");
cipher.init(Cipher.ENCRYPT_MODE, key, new IvParameterSpec(nonce));   // 12-byte nonce
byte[] sealed = cipher.doFinal(plaintext);                           // ciphertext + 16-byte tag
```

**Common mistakes.** Never reuse a nonce with the same key (the tests show that the same key and
nonce give the same ciphertext). Do not use a raw X25519 secret directly as a key; hash it or use a
KDF, as `SecureOrderServiceIntegrationTest` does with SHA-256.

## Flight Recorder (JEP 328)

**What it is.** The JVM's built-in, low-overhead event recorder, free and open source since Java 11.
Applications add their own events by extending `jdk.jfr.Event`.

```java
@Name("com.tutorials.java11.OrderPlaced")
class OrderPlacedEvent extends Event { String orderId; long amountCents; }

OrderPlacedEvent e = new OrderPlacedEvent();
e.orderId = "A-1";
e.commit();                        // nearly free when no recording is running
```

Record from code with `jdk.jfr.Recording`, or from outside with
`java -XX:StartFlightRecording=filename=app.jfr ...` (tested in `JvmFeaturesIntegrationTest`), and
read with `RecordingFile`, the `jfr` tool or JDK Mission Control.

**Common mistakes.** Event fields must be primitives, `String`, `Thread` or `Class`. Give events a
stable `@Name`, otherwise the class name (which changes on refactoring) is used.

## Unicode 10 (JEP 327)

`Character`, `String`, regex and `java.text` know Unicode 10 (Java 10 knew Unicode 8), e.g.
U+20BF BITCOIN SIGN and U+1F9D0 FACE WITH MONOCLE. Code that hard-codes "is this character
defined?" results can change between JDK versions.

## Epsilon and ZGC (JEP 318, 333): JVM / tooling, experimental

- **Epsilon** allocates but never reclaims memory. The demo runs `samples/gc/AllocateGarbage.java`
  (from source) with `-Xmx64m`: G1 finishes, Epsilon dies with `OutOfMemoryError`. Good for
  benchmarking without GC noise and for very short-lived jobs.
- **ZGC** is a concurrent collector with pause times that do not grow with the heap (Linux/x64
  only in 11).

Both need `-XX:+UnlockExperimentalVMOptions` before `-XX:+UseEpsilonGC` / `-XX:+UseZGC`;
`JvmFeaturesIntegrationTest` checks that the JVM refuses them without it.

## Removed and deprecated (JEP 320, 335, 336)

- **Removed:** the Java EE modules `java.xml.ws` (JAX-WS), `java.xml.bind` (JAXB),
  `java.activation`, `java.xml.ws.annotation` (`javax.annotation.*`), `java.transaction`, the
  CORBA module `java.corba`, and their tools (`wsgen`, `wsimport`, `xjc`, `schemagen`, `idlj`,
  `orbd`...). `javax.transaction.xa` survived in the new `java.transaction.xa` module. Fix: add the
  Jakarta artifacts (for example `jakarta.xml.bind:jakarta.xml.bind-api` plus an implementation). Take
  version 2.3.x to keep your `javax.xml.bind` imports: from 3.0 on the package is `jakarta.xml.bind`.
- **Deprecated for removal:** Nashorn (`jdk.scripting.nashorn`, removed in 15) and Pack200
  (removed in 14). The example reads the `@Deprecated(forRemoval = true)` annotations at run time.
- Also removed: `Thread.destroy()`, `Thread.stop(Throwable)`, the Applet/Web Start support of
  Oracle JDK, and JavaFX from the Oracle JDK download (now OpenJFX).

## JVM / tooling, no code

- **JEP 309, dynamic class-file constants:** a new constant-pool form `CONSTANT_Dynamic` whose
  value is computed by a bootstrap method on first use. It is for compiler and language
  implementers; javac 11 does not emit it for ordinary Java code.
- **JEP 331, low-overhead heap profiling:** a JVMTI sampling hook for allocation profilers; there is
  no Java API to call.
- **JEP 315, AArch64 intrinsics:** faster `Math.sin/cos/log` and string intrinsics on ARM64.

## How to run

```bash
# with JDK 11 (.java-version says 11)
export JAVA_HOME=/path/to/jdk-11
make test               # unit + integration + regression
make test-unit          # or one suite at a time
make test-integration
make test-regression
make golden             # rewrite tests/regression/golden/*.txt after an intended change

# one demo (run from this folder: some demos launch the samples/ programs)
mvn -q compile
java -cp target/classes com.tutorials.java11.httpclient.HttpClientExample
java samples/sourcelaunch/Hello.java Ada
```

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/`. From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java11.httpclient.HttpClientExample   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make (this version needs no JVM flags: the pom gives the test JVM none):

```bash
mvn -q compile && java -cp target/classes com.tutorials.java11.httpclient.HttpClientExample
```

### Main class per feature

| Feature | Main class |
|---|---|
| `Files.readString` / `writeString`, `Path.of` | `com.tutorials.java11.files.FilesExample` |
| `Optional.isEmpty`, `Predicate.not`, `toArray(IntFunction)`, `asMatchPredicate` | `com.tutorials.java11.functional.FunctionalAdditionsExample` |
| HTTP Client | `com.tutorials.java11.httpclient.HttpClientExample` |
| Null streams, `InputStream.readNBytes(int)`, `ByteArrayOutputStream.writeBytes` | `com.tutorials.java11.iostreams.NullStreamsExample` |
| Flight Recorder | `com.tutorials.java11.jfr.FlightRecorderExample` |
| Epsilon no-op GC; ZGC | `com.tutorials.java11.jvm.GarbageCollectorsExample` |
| `var` in lambda parameters | `com.tutorials.java11.lambdavar.LambdaVarExample` |
| Nest-based access control | `com.tutorials.java11.nestmates.NestmatesExample` |
| Remove Java EE and CORBA modules; Deprecate Nashorn, deprecate Pack200 | `com.tutorials.java11.removals.RemovalsExample` |
| Curve25519/Curve448 key agreement, ChaCha20-Poly1305, TLS 1.3 | `com.tutorials.java11.security.ModernCryptoExample` |
| Launch single-file source programs (`java Hello.java`, shebang scripts) | `com.tutorials.java11.sourcelaunch.SourceLaunchExample` |
| New `String` methods (`isBlank`, `lines`, `strip*`, `repeat`), `Character.toString(int)` | `com.tutorials.java11.stringapi.StringApiExample` |
| `TimeUnit.convert(Duration)` | `com.tutorials.java11.timeunit.TimeUnitExample` |
| Unicode 10 | `com.tutorials.java11.unicode.Unicode10Example` |

## Upgrading from Java 10

- **Java EE and CORBA are gone.** `javax.xml.bind`, `javax.xml.ws`, `javax.activation`,
  `javax.annotation` and `org.omg.CORBA` now come from Maven dependencies. This is the most common
  upgrade break.
- **Nashorn and Pack200** print deprecation warnings; plan replacements (GraalJS, plain zip/jar).
- **TLS 1.3** is enabled by default; very old servers or middleboxes may need `jdk.tls.client.protocols`.
- **Unicode 10** data changes `Character.isDefined`, `getType` and regex classes for new code points.
- The Oracle JDK became a commercial-license build that matches OpenJDK; free builds come from
  OpenJDK vendors. Flight Recorder and Mission Control are open source now.
- `Thread.destroy()` and `Thread.stop(Throwable)` were removed (`destroy` had never been
  implemented, and `stop(Throwable)` had thrown `UnsupportedOperationException` since Java 8).
