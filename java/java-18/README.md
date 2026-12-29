# Java 18: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-18.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

Released **22 March 2022** (JSR 393). Java 18 is a **non-LTS** feature release: six months of
updates, then Java 19 replaced it. The LTS before it is Java 17, the next one Java 21.

Java 18 is a "quality of life" release: UTF-8 everywhere, a built-in file server, real code
samples in Javadoc and a pluggable DNS resolver, plus the second preview of pattern matching
for `switch` and the start of the end of finalization.

| Feature | JEP / API | Status | Package (`com.tutorials.java18.`) | Tests |
|---|---|---|---|---|
| UTF-8 by default | JEP 400, `PrintStream.charset()`, `Charset.forName(name, fallback)` | Standard | `utf8default` | `Utf8ByDefaultTest`, `StaticSiteIntegrationTest`, `BehaviourRegressionTest` |
| Simple Web Server (`jwebserver`, `SimpleFileServer`) | JEP 408, `HttpHandlers`, `Filter.adaptRequest`, `HttpRequest.Builder.HEAD()` | Standard | `simplewebserver` | `SimpleWebServerTest`, `StaticSiteIntegrationTest`, `ResolverSpiIntegrationTest` |
| Code snippets in Javadoc (`@snippet`) | JEP 413 | Standard (javadoc tool) | `javadocsnippets` + `samples/javadoc-snippets` | `JavadocSnippetsTest`, `JavadocSnippetSamplesIntegrationTest` |
| Core reflection reimplemented with method handles | JEP 416 | JVM internals | `corereflection` | `MethodHandleReflectionTest`, `BehaviourRegressionTest` |
| Internet-address resolution SPI | JEP 418 | Standard | `inetaddressresolver` + `samples/inet-resolver` | `TutorialResolverProviderTest`, `ResolverSpiIntegrationTest` |
| Pattern matching for `switch` | JEP 420 | **Preview** (2nd preview) | `preview.patternswitch` | `unit.preview.PatternSwitchTest`, `integration.preview.ShapeApiIntegrationTest`, `regression.preview.*` |
| Deprecate finalization for removal | JEP 421, `--finalization=disabled` | Standard (deprecation) | `finalization` | `CleanerInsteadOfFinalizeTest`, `BehaviourRegressionTest` |
| Ceiling / exact division | `Math.ceilDiv`, `ceilMod`, `ceilDivExact`, `floorDivExact`, `divideExact`, `unsignedMultiplyHigh` | Standard (API) | `mathdivision` | `CeilingDivisionTest`, `BehaviourRegressionTest` |
| Reproducible `Properties.store` | sorted keys + `java.properties.date` | Standard (API behaviour) | `propertiesstore` | `ReproduciblePropertiesTest`, `BehaviourRegressionTest` |
| Small API additions | `Duration.isPositive`, `Subject.callAs/current`, `SourceVersion` and `Runtime.Version`, Security Manager disallowed | Standard (API) | `smallapis` | `SmallApiAdditionsTest`, `BehaviourRegressionTest` |
| Vector API | JEP 417 | Incubator (3rd), `jdk.incubator.vector` | none (see below) | none |
| Foreign Function & Memory API | JEP 419 | Incubator (2nd), `jdk.incubator.foreign` | none (see below) | none |

Every package has one class with small static methods, a `demo(PrintStream)` that prints a
deterministic walkthrough (compared with `tests/regression/golden/<name>.txt`) and a `main`.

## UTF-8 by default (JEP 400)

**What it is.** `Charset.defaultCharset()` is UTF-8 on every OS. Every API that takes no
charset (`FileReader`, `FileWriter`, `new String(bytes)`, `String.getBytes()`,
`InputStreamReader`, `Scanner`, `PrintStream`...) therefore reads and writes UTF-8.

**The problem it solves.** The default used to come from the OS: UTF-8 on Linux/macOS,
windows-1252 (or another code page) on Windows. A file written on one machine came back as
mojibake on another, and the bug only showed up in production on "the other" OS.

```java
try (Writer w = new FileWriter(file)) {   // no charset: UTF-8 on Java 18+, everywhere
    w.write("Grüße, Καλημέρα, नमस्ते ☕");
}
Charset.forName("x-unknown", StandardCharsets.ISO_8859_1); // new: fallback instead of exception
new PrintStream(out).charset();                            // new: which charset does it use?
```

**When to use it.** Nothing to do: it is the default. Keep passing `StandardCharsets.UTF_8`
explicitly in library code that must also run on Java 17 and older.

**Common mistakes.**
* Assuming the *console* is UTF-8 too. `System.out` still encodes with the console's charset
  (Java 19 adds `stdout.encoding` to say which one); `native.encoding` tells you what the OS uses.
* Reading old files written in a legacy code page without naming that charset. Name it, or start
  the JVM with `-Dfile.encoding=COMPAT` as a temporary bridge (pinned by
  `fileEncodingCompatRestoresThePlatformDefault`).
* Expecting `Charset.forName(name, fallback)` to throw for a bad name: it returns the fallback
  for unknown *and* illegal names; only `null` throws.

## Simple Web Server (JEP 408)

**What it is.** A minimal HTTP/1.1 server that serves files from one folder: the `jwebserver`
tool and the `com.sun.net.httpserver.SimpleFileServer` API (module `jdk.httpserver`). Java 18
also added `HttpHandlers.of`, `HttpHandlers.handleOrElse`, `Filter.adaptRequest`, `Request`,
`Headers.of` and a `HttpServer.create` overload that takes the handler and filters.

**The problem it solves.** Testing a client, browsing generated docs or teaching HTTP needed a
third-party server (Python's `http.server`, an npm package, a servlet container).

```java
HttpServer server = SimpleFileServer.createFileServer(
        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),   // port 0: any free port
        Path.of("/abs/path/to/site"), SimpleFileServer.OutputLevel.NONE);
server.start();
// command line equivalent: jwebserver -b 127.0.0.1 -p 8000 -d /abs/path/to/site
```

**When to use it.** Prototypes, tests that need a file to download, quick local previews.
It is not a production server: GET/HEAD only (`POST`, `PUT` and the other standard methods get 405, an unknown one 501), no
HTTPS, no caching headers beyond `Last-Modified`.

**Common mistakes.** Passing a relative path (`IllegalArgumentException`: the root must be an
absolute directory). Binding to all interfaces (`-b 0.0.0.0`) on a laptop and exposing files.
Forgetting `server.stop(0)` in tests.

## Code snippets in Javadoc (JEP 413)

**What it is.** The `{@snippet ...}` tag: inline code in the comment, or external code from a
file in a `snippet-files` folder (or on `--snippet-path`), optionally only a named region.
Markup comments such as `// @highlight substring="x"`, `// @replace regex=... replacement=...`
and `// @link substring="Foo" target="Foo"` decorate the rendered code.

**The problem it solves.** `<pre>{@code ...}</pre>` cannot contain unbalanced braces or a
leading `@`, is never compiled, and silently rots when the API changes.

```java
/**
 * {@snippet :
 * long total = calculator.totalCents(2, 1_999); // @highlight substring="totalCents"
 * }
 * {@snippet class="CheckoutExample" region="checkout"}
 */
```

`samples/javadoc-snippets` is a complete example; the integration test runs the javadoc tool
on it through `ToolProvider.getSystemDocumentationTool()` and also compiles and runs the
external snippet file, which is the whole point of external snippets.

**When to use it.** Every code sample in API docs written for Java 18+ docs.

**Common mistakes.** Putting external snippet files somewhere javadoc does not look (they must
be in `<package>/snippet-files` or on `--snippet-path`); markup comments on the wrong line
(`@link` only acts on the line it is on, or the next line if it ends with `:`); forgetting that
regions are closed with `// @end`.

## Core reflection with method handles (JEP 416)

**What it is.** `Method.invoke`, `Constructor.newInstance` and `Field.get/set` are now built
on `java.lang.invoke` method handles instead of three older mechanisms (native stubs, generated
bytecode after ~15 calls, Unsafe field accessors). JVM / library internals: **the API and its
exceptions are unchanged**, which `MethodHandleReflectionTest` pins.

**When it matters.** Code that parses stack traces through reflection sees different frames.
In Java 18 to 21, `-Djdk.reflect.useDirectMethodHandle=false` restores the old implementation
(removed in Java 22).

## Internet-address resolution SPI (JEP 418)

**What it is.** `java.net.spi.InetAddressResolverProvider` lets you replace how `InetAddress`
resolves names. The JDK looks the provider up once with `ServiceLoader`, gives it the built-in
resolver to delegate to, and uses it for every look-up in the JVM (including `HttpClient`).

```java
public final class TutorialResolverProvider extends InetAddressResolverProvider {
    public InetAddressResolver get(Configuration config) {
        return withFallback(config.builtinResolver());   // table first, then the OS
    }
    public String name() { return "tutorial-table-resolver"; }
}
// META-INF/services/java.net.spi.InetAddressResolverProvider:
// com.tutorials.java18.inetaddressresolver.TutorialResolverProvider
```

**When to use it.** Tests with fake host names, pure-Java DNS clients, service discovery.

**Common mistakes.** Returning an empty stream for an unknown name (throw
`UnknownHostException` instead); trying to implement `Configuration` yourself (it is sealed:
only the JDK creates it); expecting to switch providers at run time (the choice is made once).
`ResolverSpiIntegrationTest` starts a fresh JVM with `samples/inet-resolver` on the class path
and then connects to the Simple Web Server through the made-up name `web.tutorial.test`.

## Pattern matching for switch (JEP 420, PREVIEW)

**What it is.** `case` labels that test a type and bind a variable, Java 18 flavour:

```java
return switch (value) {
    case null -> "null";                          // no NullPointerException
    case String s && s.isEmpty() -> "empty";      // guarded pattern: && (Java 19+: when)
    case String s -> "string of length " + s.length();
    case Shape shape -> "area " + area(shape);    // sealed: no default needed in area()
    default -> "something else";
};
```

**The problem it solves.** Long `if (o instanceof A a) ... else if ...` chains, and the
inability to switch over a sealed hierarchy with compiler-checked exhaustiveness.

**What changed in this second preview.** A constant label must come before a guarded pattern of
the same type (`case 0` before `case Integer i && i > 0`), and exhaustiveness is more precise
for sealed generic hierarchies.

**Common mistakes.** Putting the unguarded case first (compile error: it dominates the guarded
one); forgetting that without `case null` the switch still throws `NullPointerException` (in
Java 17 and 18 a type pattern for the whole selector type, `case Object o` here, matches `null`
too; from 19 on it does not);
falling through into a pattern that binds a variable (compile error). The syntax changed later
(`when` guards in 19, parenthesized patterns removed in 21), so preview code must be updated
when you move JDKs.

## Deprecate finalization for removal (JEP 421)

**What it is.** `Object.finalize()`, `Runtime.runFinalization()` and
`System.runFinalization()` are `@Deprecated(forRemoval = true)`. The new launcher option
`--finalization=disabled` turns finalizers off so you can test whether anything still needs
them, and JFR records `jdk.FinalizerStatistics`.

**The replacement.** `AutoCloseable` + try-with-resources for the normal path, and a
`java.lang.ref.Cleaner` as a safety net:

```java
private static final Cleaner CLEANER = Cleaner.create();
NativeBuffer(String handle) { cleanable = CLEANER.register(this, new State(handle)); }
public void close() { cleanable.clean(); }   // runs the action at most once
```

**Common mistakes.** A cleaning action that references the object (a lambda capturing `this`
or a non-static inner class): the object never becomes unreachable. One `Cleaner` per object
(each has its own thread).

## Ceiling and exact division (API)

`Math.ceilDiv(31, 10) == 4` replaces `(a + b - 1) / b`, which overflows near `MAX_VALUE` and is
wrong for negative numbers. `ceilMod` is the matching remainder, `ceilDivExact`,
`floorDivExact` and `divideExact` throw `ArithmeticException` on `MIN_VALUE / -1`, and
`unsignedMultiplyHigh` returns the high 64 bits of an unsigned 128-bit product. Mistake to
avoid: mixing `ceilDiv` with `%` (use `ceilMod`; `%` belongs to truncating division).

## Reproducible Properties.store (API behaviour)

`Properties.store` now writes keys in sorted order, and `-Djava.properties.date="..."` replaces
the timestamp comment, so generated `.properties` files are byte-identical between builds. The
property is read when the JVM starts: set it on the command line, not with
`System.setProperty` at run time (the regression test does it in a child JVM).

## Small API additions

`Duration.isPositive()`; `Subject.callAs(subject, callable)` and `Subject.current()` replacing
`doAs`/`getSubject` (deprecated for removal with the Security Manager); `SourceVersion.valueOf(Runtime.Version)`
and `SourceVersion.runtimeVersion()`; `java.security.manager` now defaults to `disallow`, so
`System.setSecurityManager` throws `UnsupportedOperationException` unless the JVM is started
with `-Djava.security.manager=allow`.

## Vector API and FFM API (incubators, documented only)

* **JEP 417, Vector API (third incubator)**, module `jdk.incubator.vector`: SIMD computations
  that compile to vector instructions. Still incubating in Java 25.
* **JEP 419, Foreign Function & Memory API (second incubator)**, module `jdk.incubator.foreign`:
  the replacement for JNI and `sun.misc.Unsafe` memory access. It moved to `java.lang.foreign`
  as a preview in Java 19 (see `java/java-19`) and became final in Java 22.

Both need `--add-modules` and their APIs changed in every release, so this folder documents
them instead of pinning code to an API that no later JDK has. The Java 19 and 20 folders show
the FFM API with code.

## How to run

Use the JDK named in `.java-version` (18). Because of the preview example, the build passes
`--enable-preview`, which only works on exactly JDK 18.

```
JAVA_HOME=/path/to/jdk-18 make test               # unit + integration + regression
make test-unit | make test-integration | make test-regression
make golden                                       # rewrite tests/regression/golden/*.txt, then review the diff
mvn -q compile && java --enable-preview -cp target/classes com.tutorials.java18.utf8default.Utf8ByDefault
java -cp target/classes:samples/inet-resolver com.tutorials.java18.inetaddressresolver.SystemLookupMain
java -Dfile.encoding=COMPAT -cp target/classes com.tutorials.java18.utf8default.CharsetReport
```

Without JDK 18 you can still check the standard examples on a newer JDK; the `no-preview`
profile leaves out the `preview` packages and flags:

```
JAVA_HOME=/path/to/jdk-21 mvn test -Pno-preview -Dmaven.compiler.release=18
```

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/` (the child-JVM entry points marked
in the table print what the integration tests check instead). From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java18.utf8default.Utf8ByDefault   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make, with the JVM flags the test JVM gets from `pom.xml` (the Makefile's `JAVA_FLAGS`):

```bash
mvn -q compile && java --enable-preview -cp target/classes \
     com.tutorials.java18.utf8default.Utf8ByDefault
```

Two classes are entry points for child JVMs; `make run` and `make run-all` start them the way
the tests do. `SystemLookupMain` needs the provider registration from `samples/inet-resolver` on
the class path (without it every `*.tutorial.test` name goes to the real DNS and fails):

```bash
java --enable-preview -cp target/classes:samples/inet-resolver \
     com.tutorials.java18.inetaddressresolver.SystemLookupMain
```

`CharsetReport` prints this machine's charset settings, so its `native.encoding` line depends on
your OS locale; add `-Dfile.encoding=COMPAT` by hand to see the pre-18 default.

### Main class per feature

| Feature | Main class |
|---|---|
| Core reflection reimplemented with method handles | `com.tutorials.java18.corereflection.MethodHandleReflection` |
| Deprecate finalization for removal | `com.tutorials.java18.finalization.CleanerInsteadOfFinalize` |
| Internet-address resolution SPI | `com.tutorials.java18.inetaddressresolver.ResolverExample` |
| Internet-address resolution SPI: system-wide look-ups (child-JVM entry point) | `com.tutorials.java18.inetaddressresolver.SystemLookupMain` |
| Code snippets in Javadoc (`@snippet`) | `com.tutorials.java18.javadocsnippets.JavadocSnippets` |
| Ceiling / exact division | `com.tutorials.java18.mathdivision.CeilingDivision` |
| Pattern matching for `switch` | `com.tutorials.java18.preview.patternswitch.PatternSwitch` |
| Reproducible `Properties.store` | `com.tutorials.java18.propertiesstore.ReproducibleProperties` |
| Simple Web Server (`jwebserver`, `SimpleFileServer`) | `com.tutorials.java18.simplewebserver.SimpleWebServerExample` |
| Small API additions | `com.tutorials.java18.smallapis.SmallApiAdditions` |
| UTF-8 by default: charset report (child-JVM probe) | `com.tutorials.java18.utf8default.CharsetReport` |
| UTF-8 by default | `com.tutorials.java18.utf8default.Utf8ByDefault` |

## Upgrading from Java 17

* **Default charset is UTF-8.** Code that relied on the OS default (most visible on Windows)
  now reads/writes UTF-8. Check `native.encoding`, pass explicit charsets for legacy files, or
  use `-Dfile.encoding=COMPAT` while migrating.
* **Security Manager disallowed by default.** `System.setSecurityManager` throws
  `UnsupportedOperationException` unless `-Djava.security.manager=allow`.
* **Finalization deprecated for removal.** Expect `removal` warnings for `finalize()`
  overrides; try `--finalization=disabled` in your tests.
* **`Thread.stop` is terminally deprecated** (it starts throwing in Java 20);
  `Subject.doAs`/`getSubject` deprecated for removal.
* **`Properties.store` output order changed** (sorted keys): tests comparing stored text to a
  fixed string may need updating.
* **`com.sun.net.httpserver.Headers` rejects `null` keys and values** with
  `NullPointerException`.
* **SHA-1 signed JARs are treated as unsigned** (unless timestamped before 2019), and `cacerts`
  is now a password-less PKCS12 file.
* **Core reflection** goes through method handles: deeper stack traces through
  `Method.invoke`; `-Djdk.reflect.useDirectMethodHandle=false` restores the old code until Java 22.
* **javac** omits unused `this$0` fields in inner classes, so enclosing instances can be
  collected earlier (serializable inner classes keep the field).

## Previews in this release

Pattern matching for `switch` (JEP 420) is a preview: its classes compile and run only with
`--enable-preview` on JDK 18. The `&&` guards shown here exist only in Java 17 and 18: Java 19
switched to `when`. Parenthesized patterns lasted until Java 20; Java 21 made the feature final
without them. The preview code lives in `com.tutorials.java18.preview` and
its tests in `tests/*/preview`.
