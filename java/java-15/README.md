# Java 15: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-15.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

**Released:** 15 September 2020 · **LTS:** no (non-LTS, six-month release; the next LTS was Java 17)

Java 15 finalised **text blocks**, added **hidden classes** and **EdDSA** signatures, made **ZGC** and
**Shenandoah** production garbage collectors, switched **helpful NullPointerException messages** on by
default, and removed **Nashorn**. It also previewed three language features that became the core of
"data-oriented programming" in later releases: **sealed classes** (first preview), **records** (second
preview) and **pattern matching for `instanceof`** (second preview).

Every feature below has its own package under `src/main/java/com/tutorials/java15/`, a runnable
`demo`, unit tests, and a golden file that pins the demo output.

## Features

| Feature | JEP / API | Status | Package | Tests |
|---|---|---|---|---|
| Text blocks | JEP 378 | Standard | `textblocks` | `TextBlocksExampleTest`, `BehaviourRegressionTest` (CRLF), golden |
| `String.formatted`, `stripIndent`, `translateEscapes`, `CharSequence.isEmpty` | API | Standard | `stringapi` | `StringApiExampleTest`, golden |
| Sealed classes | JEP 360 | **Preview (1st)** | `sealedclasses` | `SealedClassesExampleTest`, `OrderReportIntegrationTest`, golden |
| Records | JEP 384 | **Preview (2nd)** | `records` | `RecordsExampleTest`, `OrderReportIntegrationTest`, golden |
| Pattern matching for `instanceof` | JEP 375 | **Preview (2nd)** | `patternmatching` | `PatternMatchingExampleTest`, `OrderReportIntegrationTest`, golden |
| Hidden classes | JEP 371 | Standard | `hiddenclasses` | `HiddenClassesExampleTest`, `SignedPluginIntegrationTest`, golden |
| EdDSA signatures (Ed25519 / Ed448) | JEP 339 | Standard | `eddsa` | `EdDsaExampleTest`, `SignedPluginIntegrationTest`, golden |
| Helpful NPE messages on by default | JDK-8233014 (JEP 358 from 14) | JVM default | `helpfulnpe` | `HelpfulNpeExampleTest`, `JvmFlagsIntegrationTest`, golden |
| `Math.absExact`, `TreeMap` overrides, `NoSuchElementException(msg, cause)`, monetary grouping separator, Unicode 13, `Lookup.ensureInitialized` | API | Standard | `smallapis` | `SmallApisExampleTest`, golden |
| Reimplemented `DatagramSocket` | JEP 373 | JVM / implementation | `datagramsocket` | `DatagramSocketExampleTest`, golden |
| ZGC production | JEP 377 | JVM | `jvmchanges` | `JvmFlagsIntegrationTest` |
| Shenandoah production | JEP 379 | JVM | `jvmchanges` | `JvmFlagsIntegrationTest` (skipped on builds without Shenandoah) |
| Biased locking disabled and deprecated | JEP 374 | JVM | `jvmchanges` | `JvmChangesExampleTest`, `JvmFlagsIntegrationTest` |
| Nashorn removed | JEP 372 | Removal | `jvmchanges` | `JvmChangesExampleTest`, `BehaviourRegressionTest` |
| RMI Activation deprecated for removal | JEP 385 | Deprecation | (README only) | `BehaviourRegressionTest` |
| Foreign-Memory Access API | JEP 383 | Incubator (2nd) | (README only) | `JvmChangesExampleTest` (module present) |
| Solaris and SPARC ports removed | JEP 381 | Removal | JVM / tooling, no code | – |

## Text blocks (JEP 378, standard)

**What:** a multi-line string literal between `"""` delimiters.
**Problem solved:** JSON, SQL, HTML or test fixtures written as `"..." + "\n" +` chains are hard to
read and easy to break.

```java
String json = """
    {
      "id": 42
    }
    """;            // == "{\n  \"id\": 42\n}\n"
```

Rules: the opening `"""` is followed by a line break; incidental indentation (the minimum over all
non-blank lines *and the closing delimiter line*) is removed; trailing spaces are stripped; line
endings become `\n`; escapes are processed last. New escapes: `\<newline>` joins lines, `\s` is a
space that survives stripping.

**When to use:** any literal of more than one line. Combine with `formatted(...)` for templates.
**Common mistakes:** expecting no trailing newline when the closing `"""` is on its own line; moving the
closing delimiter left by accident (that *adds* indentation); relying on trailing spaces without `\s`;
using text blocks to build SQL from user input (still use `PreparedStatement`).

## String API (standard)

`formatted`, `stripIndent` and `translateEscapes` were preview APIs in 13/14 and are final in 15;
`CharSequence.isEmpty()` is new.

```java
"%-8s x%3s".formatted("book", 3);    // "book     x  3"
"  a\n    b".stripIndent();           // "a\n  b"
"tab\\there".translateEscapes();      // "tab<TAB>here"
new StringBuilder().isEmpty();        // true (was length() == 0)
```

**Common mistakes:** `formatted` always uses the default locale, even for `%d` (under `ar-EG`
a `LIMIT %d` in an SQL template gets Arabic-Indic digits), so use `%s` for plain integers or
`String.format(Locale.ROOT, ...)`; `stripIndent` on a string that ends with `\n` keeps the indentation (the empty last
line has indentation 0, just like a closing delimiter at column 0); `translateEscapes` does *not* handle
`\uXXXX` (that is a compiler-level escape) and throws `IllegalArgumentException` for unknown escapes;
`isEmpty` is not `isBlank`.

## Sealed classes (JEP 360, preview 1)

**What:** `sealed interface Shape permits Circle, Square, Rectangle`; each permitted subclass is
`final`, `sealed` or `non-sealed`. If all subclasses are in the same file, `permits` can be omitted.
**Problem solved:** model "one of a fixed set of alternatives" without making the base type
inaccessible; the compiler and readers know every case.

```java
public sealed interface Shape permits Circle, Square, Rectangle { double area(); }
public static final class Circle implements Shape { ... }
public static sealed class Square implements Shape permits ColoredSquare { ... }
public static non-sealed class Rectangle implements Shape { ... }   // open again
```

**When to use:** domain alternatives (payment kinds, AST nodes, results/errors).
**Common mistakes:** forgetting the modifier on a permitted subclass (compile error); putting permitted
subclasses in another package of an unnamed module (compile error); expecting an exhaustive `switch` in
15 (that arrives in 21). In 15, reflection offered `Class.isSealed()` and `Class.permittedSubclasses()`
(returning `ClassDesc[]`); 16 replaced the latter with `getPermittedSubclasses()` (`Class<?>[]`), so the
code here only uses `isSealed()`.

## Records (JEP 384, preview 2)

**What:** `record Point(int x, int y) {}` generates private final fields, the canonical constructor,
accessors `x()`/`y()`, `equals`, `hashCode`, `toString` (`Point[x=1, y=2]`).
**Problem solved:** data carriers without boilerplate, with clear intent: the state is the components.

```java
record Range(int low, int high) {
    Range {                                   // compact constructor
        if (low > high) throw new IllegalArgumentException(...);
    }
}
```

New in this second preview: local enums and interfaces (local records worked in 14 already), a canonical
constructor that need not be public, and a compile error when a compact constructor assigns a field
(assign the *parameter* to normalise instead).

**When to use:** DTOs, value objects, multiple return values, map keys, intermediate stream results
(local records).
**Common mistakes:** array components (equals compares references; copy them defensively);
mutable components (records are only *shallowly* immutable: `List.copyOf` in the constructor);
trying to add instance fields or extend another class (records are final and extend `java.lang.Record`).

## Pattern matching for instanceof (JEP 375, preview 2)

**What:** `if (obj instanceof String s) { ... s ... }` tests, casts and binds in one step.

```java
if (value instanceof Integer i && i > 100) return "large integer " + i;
if (!(value instanceof String s) || s.isEmpty()) return "?";
return s.substring(0, 1);                    // s in scope: flow scoping
```

**When to use:** `equals` implementations, handling of heterogeneous values, visitors over sealed types.
**Common mistakes:** using the binding to the right of `x instanceof String s ||` (not in scope there; it is
in scope after the negated `!(x instanceof String s) ||`, as in the second line above); assigning to the binding
(final in 15; allowed from 16); matching an `Object` against `List<String>` (compile error, use `List<?>`).

## Hidden classes (JEP 371, standard)

**What:** `MethodHandles.Lookup.defineHiddenClass(bytes, initialize, options...)` defines a class that
cannot be found by name, is unloadable independently, and is reachable only through its `Class` /
`Lookup`. Lambdas are implemented as hidden classes since 15.
**Problem solved:** frameworks (proxies, generated accessors, scripting engines) no longer need
`Unsafe.defineAnonymousClass` or a throw-away class loader.

```java
Lookup hidden = MethodHandles.lookup().defineHiddenClass(bytes, true);
Class<?> c = hidden.lookupClass();           // c.isHidden() == true, name "pkg.X/0x..."
Class.forName(c.getName());                  // ClassNotFoundException
```

**When to use:** runtime code generation in libraries. **Common mistakes:** bytes for a class in
another package than the lookup (`IllegalArgumentException`); expecting `Class.forName` or other
classes to link to it by name; forgetting `ClassOption.STRONG` when the class must live as long as its
loader.

## EdDSA (JEP 339, standard)

**What:** Ed25519 / Ed448 signatures (RFC 8032) through the normal JCA API, plus `EdECPrivateKeySpec`,
`EdECPublicKeySpec`, `EdECPoint`, `NamedParameterSpec.ED25519`.
**Problem solved:** fast, small, deterministic signatures with no per-signature randomness to get wrong.

```java
KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
Signature s = Signature.getInstance("Ed25519");
s.initSign(pair.getPrivate()); s.update(msg); byte[] sig = s.sign();   // 64 bytes
```

The demo reproduces RFC 8032 test vector 1 exactly. **Common mistakes:** expecting different signatures
for the same message (EdDSA is deterministic by design); mixing curves (an Ed448 key with an `Ed25519`
`Signature`); hand-rolling key encodings instead of `X509EncodedKeySpec` / `PKCS8EncodedKeySpec`.

## Helpful NullPointerException messages (on by default)

JEP 358 (Java 14) computes messages such as
`Cannot read field "name" because "order.customer" is null`; Java 15 enables
`-XX:+ShowCodeDetailsInExceptionMessages` by default.
**Common mistakes:** expecting a message from `new NullPointerException()` or
`Objects.requireNonNull(x)` (only JVM-raised NPEs get one); expecting local variable names from classes
compiled without `-g` (you get `<local1>` or `<parameter1>`). Turn it off with `-XX:-ShowCodeDetailsInExceptionMessages`
if logs must not reveal code details (the integration test does exactly that).

## Smaller APIs

`Math.absExact` / `StrictMath.absExact` throw for `MIN_VALUE` instead of returning a negative number;
`TreeMap` overrides `putIfAbsent`, `computeIfAbsent`, `computeIfPresent`, `compute`, `merge` (one tree
walk); `NoSuchElementException(String, Throwable)` and `(Throwable)`;
`DecimalFormatSymbols.get/setMonetaryGroupingSeparator`; Unicode 13.0 (e.g. block
`SYMBOLS_FOR_LEGACY_COMPUTING`); `MethodHandles.Lookup.ensureInitialized(Class)`;
`SocketChannel.open(ProtocolFamily)` / `ServerSocketChannel.open(ProtocolFamily)`.

## DatagramSocket reimplementation (JEP 373)

`DatagramSocket` / `MulticastSocket` now run on the NIO `DatagramChannel` implementation. The API is
unchanged; the demo and tests show that a loopback round trip, UTF-8 payloads, truncation to the receive
buffer and empty datagrams behave as before. Fallback in 15–17: `-Djdk.net.usePlainDatagramSocketImpl=true`
(removed in 18).

## JVM / tooling changes

* **ZGC (JEP 377) and Shenandoah (JEP 379)** are product features: `-XX:+UseZGC` and
  `-XX:+UseShenandoahGC` need no `-XX:+UnlockExperimentalVMOptions`. Checked by launching
  `java -XX:+UseZGC -version` in `JvmFlagsIntegrationTest`. Shenandoah is not in every vendor's build
  (Oracle's JDK lacks it), so that test is skipped where the option is unrecognised.
* **Biased locking (JEP 374)** is off by default and deprecated; `-XX:+UseBiasedLocking` prints a
  deprecation warning (tested).
* **Nashorn removed (JEP 372):** no `jdk.scripting.nashorn` module, no `jjs`; `ScriptEngineManager`
  returns `null` for "nashorn". Use the standalone `org.openjdk.nashorn:nashorn-core` or GraalJS.
* **Foreign-Memory Access API, 2nd incubator (JEP 383):** module `jdk.incubator.foreign`. Not used in
  code because incubator APIs change incompatibly every release (final as `java.lang.foreign` in 22);
  the tests only check that the module ships.
* **RMI Activation deprecated for removal (JEP 385)** – removed in 17.
* **Solaris/SPARC ports removed (JEP 381)** – JVM / tooling, no code.

## How to run

Use the JDK named in `.java-version` (15). Preview features need exactly this version.

```bash
export JAVA_HOME=/path/to/jdk-15
make test               # unit + integration + regression
make test-unit
make test-integration
make test-regression
make golden             # rewrite tests/regression/golden/*.txt after an intended change
mvn -q compile && java --enable-preview -cp target/classes com.tutorials.java15.records.RecordsExample
```

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/`. From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java15.textblocks.TextBlocksExample   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make, with the JVM flags the test JVM gets from `pom.xml` (the Makefile's `JAVA_FLAGS`):

```bash
mvn -q compile && java --enable-preview -cp target/classes \
     com.tutorials.java15.textblocks.TextBlocksExample
```

### Main class per feature

| Feature | Main class |
|---|---|
| Reimplemented `DatagramSocket` | `com.tutorials.java15.datagramsocket.DatagramSocketExample` |
| EdDSA signatures (Ed25519 / Ed448) | `com.tutorials.java15.eddsa.EdDsaExample` |
| Helpful NPE messages on by default | `com.tutorials.java15.helpfulnpe.HelpfulNpeExample` |
| Hidden classes | `com.tutorials.java15.hiddenclasses.HiddenClassesExample` |
| JVM / tooling changes (ZGC and Shenandoah production, biased locking, Nashorn removed) | `com.tutorials.java15.jvmchanges.JvmChangesExample` |
| Pattern matching for `instanceof` | `com.tutorials.java15.patternmatching.PatternMatchingExample` |
| Records | `com.tutorials.java15.records.RecordsExample` |
| Sealed classes | `com.tutorials.java15.sealedclasses.SealedClassesExample` |
| Smaller APIs (`Math.absExact`, `TreeMap` overrides, Unicode 13, ...) | `com.tutorials.java15.smallapis.SmallApisExample` |
| `String.formatted`, `stripIndent`, `translateEscapes`, `CharSequence.isEmpty` | `com.tutorials.java15.stringapi.StringApiExample` |
| Text blocks | `com.tutorials.java15.textblocks.TextBlocksExample` |

## Upgrading from Java 14

* Text blocks: drop `--enable-preview` for them. The escapes `\s` and `\<newline>`, added in the 14 preview,
  are standard too.
* Records / pattern matching changed slightly between previews (local enums and interfaces added; compact
  constructors can no longer assign fields). Preview code compiled for 14 must be recompiled for 15.
* Nashorn is gone: code using `ScriptEngineManager().getEngineByName("nashorn")` now gets `null`.
* `-XX:+UseBiasedLocking` must be set explicitly if an old, uncontended-lock-heavy application really
  benefits; expect a warning. JDK 18 ignores the option and JDK 19 refuses to start with it.
* NPE messages now appear by default; log parsers that matched `java.lang.NullPointerException` with
  no message may need updating.
* RMI Activation users should plan a migration before 17.

## Previews in this release

Sealed classes (JEP 360, 1st preview), records (JEP 384, 2nd preview) and pattern matching for
`instanceof` (JEP 375, 2nd preview). They compile and run only with `--enable-preview` on JDK 15
exactly (the pom passes it to `javac` and to Surefire; `support.JavaProcess` passes it to child JVMs).
Records and pattern matching became standard in 16, sealed classes in 17.
