# Java 10: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-10.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

**Released:** 20 March 2018 · **LTS:** no (the first release of the strict six-month cadence;
superseded by Java 11, the next LTS, in September 2018)

Java 10 is a small release with one big language feature: **`var`** for local variables. Around
it: unmodifiable copies (`List.copyOf`, `Collectors.toUnmodifiableList`), `Optional.orElseThrow()`,
Charset overloads across the I/O classes, new Unicode locale extensions, the time-based version
scheme, and important JVM work for containers (cgroup-aware CPU and memory sizing), Application
Class-Data Sharing and a parallel full GC for G1. Every feature below has a package under
`src/main/java/com/tutorials/java10/<package>` with a runnable `demo`, and tests under `tests/`.

## Features

| Feature | JEP / API | Status | Package | Tests |
|---|---|---|---|---|
| Local-variable type inference (`var`) | JEP 286 | Standard | `localvariabletypeinference` (`VarExample`, `VarNonDenotableTypesExample`) | `VarTest`, `CompilerRulesIntegrationTest`, `BehaviourRegressionTest` |
| `List/Set/Map.copyOf` | core-libs API | Standard | `unmodifiablecopies` | `UnmodifiableCopiesTest`, `InventoryReportIntegrationTest` |
| `Collectors.toUnmodifiableList/Set/Map` | core-libs API | Standard | `unmodifiablecopies` | `UnmodifiableCopiesTest`, `BehaviourRegressionTest` |
| `Optional.orElseThrow()` (+ `OptionalInt/Long/Double`) | core-libs API | Standard | `optional` | `OptionalAndVersionTest` |
| `Reader.transferTo(Writer)` | core-libs API | Standard | `io` | `IoAndLocaleTest`, `InventoryReportIntegrationTest` |
| `ByteArrayOutputStream.toString(Charset)` | core-libs API | Standard | `io` | `IoAndLocaleTest`, `BehaviourRegressionTest` |
| Charset constructors: `PrintStream`, `PrintWriter`, `Scanner`, `Formatter`; `URLEncoder/URLDecoder(…, Charset)` | core-libs API | Standard | `io` | `IoAndLocaleTest` |
| Additional Unicode locale extensions (`cu`, `fw`, `rg`, `tz`) + `DateTimeFormatter.localizedBy` | JEP 314 | Standard | `localeextensions` | `IoAndLocaleTest`, `InventoryReportIntegrationTest` |
| Time-based release versioning, `Runtime.Version.feature()...`, `java.version.date` | JEP 322 | Standard | `versioning` | `OptionalAndVersionTest`, `JvmToolingIntegrationTest` |
| `RuntimeMXBean.getPid()`, `StampedLock.isWriteLockStamp`... | core-libs API | Standard | `apiadditions` | `JvmAndManagementTest` |
| Container awareness: cgroup limits, `-XX:ActiveProcessorCount`, `-XX:Max/Min/InitialRAMPercentage` | JDK-8146115 | JVM / tooling | `jvm` (`ContainerAwarenessExample`) | `JvmAndManagementTest`, `JvmToolingIntegrationTest` |
| Application Class-Data Sharing (AppCDS) | JEP 310 | JVM / tooling | none (uses the module's own jar) | `AppCdsIntegrationTest` |
| Parallel full GC for G1 | JEP 307 | JVM / tooling | none | `JvmToolingIntegrationTest` |
| `javah` removed (use `javac -h`) | JEP 313 | JVM / tooling | none | `JvmToolingIntegrationTest` |
| Root CA certificates in OpenJDK's `cacerts` | JEP 319 | JVM / tooling | none | `JvmToolingIntegrationTest` |
| Garbage-collector interface, thread-local handshakes, heap on alternative memory devices (`-XX:AllocateHeapAt`), experimental Graal JIT (`-XX:+UseJVMCICompiler`), consolidated JDK repository | JEPs 304, 312, 316, 317, 296 | JVM / tooling, no code | README only | none |

Test counts (JDK 11 with `--release 10`, `make test`): unit 41, integration 22, regression 33.

---

## Local-variable type inference: `var` (JEP 286)

**What it is.** `var name = initializer;` declares a local variable whose type is the static type
of the initializer. The type is fixed at compile time and appears in the class file exactly as if
you had written it; `var` is not dynamic typing.

**Problem it solves.** Repeating long generic types adds noise:
`Map<String, List<Integer>> byCustomer = new HashMap<String, List<Integer>>();`.

```java
var totals = new TreeMap<String, Integer>();     // TreeMap<String, Integer>
for (var line : lines) {                          // String
    var parts = line.split(":");                  // String[]
    var amount = Integer.parseInt(parts[1]);      // int (primitive, no boxing)
    totals.merge(parts[0], amount, Integer::sum);
}
try (var reader = new BufferedReader(new StringReader(text))) { ... }
```

Allowed: local variables with an initializer, `for` and enhanced-`for` variables,
try-with-resources. Not allowed (each one is a compile error in `CompilerRulesIntegrationTest`):
fields, method parameters, return types, `var x;`, `var x = null;`, `var a = {1, 2};`,
`var f = () -> 1;`, `var r = String::length;`, a class named `var`, and, in Java 10, lambda
parameters (`(var a, var b) -> ...` arrived in Java 11, JEP 323).

`var` also lets you keep a *non-denotable* type: the members of an anonymous class stay usable
(`var stats = new Object() { String longest; }; stats.longest = ...`), and an intersection type
such as `Serializable & Comparable<...>` keeps both views (`VarNonDenotableTypesExample`).

**When to use it.** When the initializer already makes the type obvious (`new`, a well-named
factory, a for-each over a typed collection), and to shorten noisy generic declarations.

**Common mistakes.**
* `var map = new HashMap<>();` infers `HashMap<Object, Object>`: put the type arguments on the right.
* `var list = new ArrayList<String>();` is an `ArrayList`, not a `List`; that is usually fine, but
  you cannot later assign a `LinkedList` to it.
* Literal types: `var l = 1;` is `int`, not `long`; `var b = (byte) 1; var sum = b + b;` is `int`.
* Hiding important types behind `var x = service.process(data);` makes code harder to read:
  readability is the deciding factor, not keystrokes.
* `var` is a *reserved type name*, not a keyword: `var var = 1;` compiles, `class var {}` does not.

## Unmodifiable copies: `copyOf` and `toUnmodifiable*`

**What it is.** `List.copyOf(coll)`, `Set.copyOf(coll)`, `Map.copyOf(map)` and
`Collectors.toUnmodifiableList()`, `toUnmodifiableSet()`, `toUnmodifiableMap(k, v[, merge])`.

**Problem it solves.** Defensive copies took `Collections.unmodifiableList(new ArrayList<>(input))`,
and `Collections.unmodifiableList(input)` alone is only a *view* that still shows later changes.

```java
public Article(String title, List<String> tags) {
    this.tags = List.copyOf(tags);               // immutable snapshot, nulls rejected
}
Map<Integer, String> byLength = words.stream()
        .collect(Collectors.toUnmodifiableMap(String::length, w -> w, (a, b) -> a + "+" + b));
```

**When to use it.** Constructors and setters that store a caller's collection; stream results
that should not be modified downstream.

**Common mistakes.** Null elements (and null map keys/values) throw `NullPointerException`.
`toUnmodifiableMap` without a merge function throws `IllegalStateException` on a duplicate key.
`Set.copyOf` silently drops duplicates (unlike `Set.of`, which throws). `copyOf` of a list that
is already immutable may return the same instance, so never rely on `copyOf` for identity.

## `Optional.orElseThrow()`

**What it is.** A no-argument `orElseThrow()` on `Optional`, `OptionalInt`, `OptionalLong` and
`OptionalDouble`: returns the value or throws `NoSuchElementException("No value present")`.

```java
String name = users.find(id).orElseThrow();   // same as get(), but the name says it can throw
```

**When to use it.** Whenever you would call `get()`: an absent value means a bug.
Use `orElseThrow(() -> new NotFound(id))` for a domain exception, `orElse`/`orElseGet` when
emptiness is normal. **Mistake:** wrapping every lookup in `orElseThrow()` when empty is a
legitimate result.

## Charset-based I/O, `Reader.transferTo`, `ByteArrayOutputStream.toString(Charset)`

**What it is.** New overloads that take a `Charset` instead of a charset *name*:
`new PrintStream(out, autoFlush, UTF_8)`, `new PrintWriter(out, autoFlush, UTF_8)`,
`new Scanner(in, UTF_8)`, `new Formatter(out, UTF_8, locale)`,
`URLEncoder.encode(s, UTF_8)`, `URLDecoder.decode(s, UTF_8)`, plus
`ByteArrayOutputStream.toString(Charset)` and `Reader.transferTo(Writer)`.

**Problem it solves.** The name-based variants (`"UTF-8"`) declare the checked
`UnsupportedEncodingException`, which forced pointless try/catch blocks; the name is also
typo-prone. `Reader.transferTo` removes the hand-written `char[]` copy loop.

```java
var bytes = new ByteArrayOutputStream();
try (var out = new PrintStream(bytes, true, StandardCharsets.UTF_8)) { out.print("Grüße"); }
String text = bytes.toString(StandardCharsets.UTF_8);
long copied = reader.transferTo(writer);
```

**Common mistakes.** Using the one-argument constructors (`new Scanner(in)`,
`new PrintStream(out)`), which use the platform default charset (OS-dependent before Java 18).
Decoding bytes with a different charset than they were encoded with produces mojibake
(`Grün` -> `GrÃ¼n`, shown in the demo). `transferTo` returns the number of *chars*, not bytes.

## Additional Unicode locale extensions (JEP 314) and `DateTimeFormatter.localizedBy`

**What it is.** Language tags can carry preferences after `-u-`: `cu` (currency), `fw` (first day
of week), `rg` (region override), `tz` (time zone), in addition to `ca` and `nu`.
`Currency.getInstance(Locale)`, `NumberFormat`, `WeekFields.of(Locale)` and the new
`DateTimeFormatter.localizedBy(Locale)` honour them.

```java
Currency.getInstance(Locale.forLanguageTag("en-US-u-cu-eur"));            // EUR
WeekFields.of(Locale.forLanguageTag("en-US-u-fw-mon")).getFirstDayOfWeek(); // MONDAY
WeekFields.of(Locale.forLanguageTag("en-US-u-rg-gbzzzz")).getFirstDayOfWeek(); // MONDAY (GB rules)
DateTimeFormatter.ISO_LOCAL_DATE.localizedBy(Locale.forLanguageTag("en-US-u-tz-uslax")).getZone(); // America/Los_Angeles
```

**Problem it solves.** One `Locale` can now describe "US English, but euros and a Monday week".
**Common mistakes.** `new Locale("en", "US")` has no extensions: build from a tag or with
`Locale.Builder.setUnicodeLocaleKeyword`. `withLocale` on a formatter ignores `tz`/`nu`;
`localizedBy` applies them.

## Time-based release versioning (JEP 322)

**What it is.** Versions are `$FEATURE.$INTERIM.$UPDATE.$PATCH` (`10.0.2`), a feature release
every March and September. `Runtime.Version` gained `feature()`, `interim()`, `update()`,
`patch()`; Java 9's `major()`, `minor()`, `security()` are deprecated. New system properties:
`java.version.date` (GA date) and `java.vendor.version`; `java --version` prints the date.

```java
if (Runtime.version().feature() >= 10) { ... }   // compare numbers, never strings
```

**Common mistake:** parsing `java.version` by hand, or assuming `interim` is ever non-zero
(it has stayed 0 so far).

## `RuntimeMXBean.getPid()` and `StampedLock` stamp checks

`ManagementFactory.getRuntimeMXBean().getPid()` gives the pid through JMX (no more parsing
`getName()`), and `StampedLock.isWriteLockStamp(s)`, `isReadLockStamp(s)`,
`isOptimisticReadStamp(s)`, `isLockStamp(s)` classify a stamp, which helps in assertions and when
a stamp is passed around. Never print a pid in deterministic output (the demo compares it with
`ProcessHandle.current().pid()` instead).

## Container awareness (JVM / tooling)

On Linux the JVM now reads cgroup limits (`-XX:+UseContainerSupport`, on by default), so
`Runtime.availableProcessors()`, the default heap size and the number of GC/JIT threads follow the
container instead of the host. New flags: `-XX:ActiveProcessorCount=N` overrides the CPU count;
`-XX:MaxRAMPercentage`, `-XX:InitialRAMPercentage`, `-XX:MinRAMPercentage` size the heap as a
percentage of available memory (defaults 25, 1.5625, 50), replacing `MaxRAMFraction=4`-style
flags. `JvmToolingIntegrationTest` starts JVMs with `-XX:ActiveProcessorCount=3` (and sees
`availableProcessors() == 3`) and `-XX:MaxRAMPercentage=50` (and sees it through
`HotSpotDiagnosticMXBean` with origin `VM_CREATION`).
**Mistake:** hard-coding `-Xmx` in container images instead of `-XX:MaxRAMPercentage=75`.
(These container improvements were also back-ported to 8u191.)

## Application Class-Data Sharing (JEP 310, JVM / tooling)

CDS stores pre-parsed classes in a memory-mapped archive so JVMs start faster and share memory.
Java 10 extends it to application classes:

```bash
java -XX:+UseAppCDS -Xshare:off -XX:DumpLoadedClassList=classes.lst -cp app.jar Main
java -XX:+UseAppCDS -Xshare:dump -XX:SharedClassListFile=classes.lst -XX:SharedArchiveFile=app.jsa -cp app.jar
java -XX:+UseAppCDS -Xshare:on -XX:SharedArchiveFile=app.jsa -cp app.jar Main
```

`AppCdsIntegrationTest` runs exactly these steps against this module's classes and checks the
`-Xlog:class+load` line `... source: shared objects file`.
**Mistakes:** classes from directories are not archived (use jars); the class path at run time
must match the one used for the dump; `-XX:+UseAppCDS` is needed on 10 only (JDK 11 ignores the
flag with a warning, JDK 12 refuses it and ships a default CDS archive, JDK 13 adds `-XX:ArchiveClassesAtExit`).

## Parallel full GC for G1 (JEP 307, JVM / tooling)

G1 avoids full GCs, but when one happens (for example `System.gc()` or an allocation failure) it
was single-threaded until Java 9. Java 10 runs the mark-sweep-compact with the parallel worker
threads (`-XX:ParallelGCThreads`). `JvmToolingIntegrationTest` forces a full GC with
`-XX:+UseG1GC -Xlog:gc=info,gc+task=info` and checks the `Pause Full (System.gc())` line (and on
JDK 11+, the `Using N workers of M for full compaction` line).

## `javah` removed (JEP 313) and root certificates (JEP 319)

`javah` is gone; `javac -h <dir>` (available since Java 8) writes JNI headers while compiling,
checked by `JvmToolingIntegrationTest`. OpenJDK builds now ship a populated `cacerts` with the
Oracle Java SE root CAs, so TLS to public sites works out of the box (the test opens
`$JAVA_HOME/lib/security/cacerts` and checks it is not empty).

## JVM internals without a developer-facing API

* **JEP 304, Garbage-Collector Interface**: a clean internal interface so collectors can be added
  or removed independently (it paved the way for Epsilon, ZGC and Shenandoah).
* **JEP 312, Thread-Local Handshakes**: the VM can stop individual threads instead of all of them
  at a global safepoint.
* **JEP 316, Heap Allocation on Alternative Memory Devices**: `-XX:AllocateHeapAt=/mnt/pmem`
  places the heap on, for example, NV-DIMM memory.
* **JEP 317, Experimental Java-Based JIT Compiler**: Graal as the JIT on Linux/x64 with
  `-XX:+UnlockExperimentalVMOptions -XX:+UseJVMCICompiler` (experimental, removed in 17).
* **JEP 296, Consolidate the JDK Forest**: the many Mercurial repositories became one.

---

## How to run

* JDK: the version in `.java-version` (10). Without a JDK 10, use JDK 11 and the release flag,
  which makes javac accept only the Java 10 language and API:
  `JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64 make test` (the pom sets
  `maven.compiler.release=10`).
* On a CPU with AVX-512 the JIT compiler of JDK 10 (from 2018) generates wrong code: javac crashes and
  equal strings compare as different, so tests fail at random. Limit it to AVX2, as this repo's CI does:
  `JAVA_TOOL_OPTIONS=-XX:UseAVX=2 make test`.
* `make test-unit`, `make test-integration`, `make test-regression`, `make test` (all three),
  `make golden` (rewrite `tests/regression/golden/*.txt`, then review the diff), `make clean`.
* One demo: `mvn -q compile && java -cp target/classes com.tutorials.java10.localvariabletypeinference.VarExample`
* Try the container flags: `java -XX:ActiveProcessorCount=2 -XX:MaxRAMPercentage=50 -cp target/classes com.tutorials.java10.jvm.ContainerAwarenessExample`

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/`. From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java10.localvariabletypeinference.VarExample   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make (this version needs no JVM flags: the pom gives the test JVM none):

```bash
mvn -q compile && java -cp target/classes com.tutorials.java10.localvariabletypeinference.VarExample
```

### Main class per feature

| Feature | Main class |
|---|---|
| `RuntimeMXBean.getPid()`, `StampedLock` stamp checks | `com.tutorials.java10.apiadditions.ManagementAndLockAdditionsExample` |
| Charset-based I/O, `Reader.transferTo`, `ByteArrayOutputStream.toString(Charset)` | `com.tutorials.java10.io.CharsetIoAdditionsExample` |
| Container awareness (cgroup limits, `-XX:ActiveProcessorCount`, RAM percentages) | `com.tutorials.java10.jvm.ContainerAwarenessExample` |
| Unicode locale extensions + `DateTimeFormatter.localizedBy` | `com.tutorials.java10.localeextensions.UnicodeLocaleExtensionsExample` |
| Local-variable type inference (`var`) | `com.tutorials.java10.localvariabletypeinference.VarExample` |
| Local-variable type inference (`var`) | `com.tutorials.java10.localvariabletypeinference.VarNonDenotableTypesExample` |
| `Optional.orElseThrow()` (+ `OptionalInt/Long/Double`) | `com.tutorials.java10.optional.OptionalOrElseThrowExample` |
| `List/Set/Map.copyOf`; `Collectors.toUnmodifiableList/Set/Map` | `com.tutorials.java10.unmodifiablecopies.UnmodifiableCopiesExample` |
| Time-based release versioning (`Runtime.Version.feature()`, `java.version.date`) | `com.tutorials.java10.versioning.TimeBasedVersionExample` |

## Upgrading from Java 9

* `var` is a reserved type name: a class or interface named `var` no longer compiles (variables,
  methods and packages named `var` are fine).
* `Runtime.Version.major()/minor()/security()` are deprecated: switch to
  `feature()/interim()/update()`.
* `javah` was removed: use `javac -h`.
* `-XX:+UseAppCDS` is no longer a commercial flag. Container support changes default heap and
  thread counts inside containers; check memory settings when moving images to Java 10.
* Removed or deprecated APIs: `SecurityManager.inClass`, `inClassLoader`, `classDepth`,
  `currentLoadedClass` and their kin (`checkTopLevelWindow` and friends followed in 11) and the
  `Runtime.getLocalizedInputStream/OutputStream` methods were removed; the `policytool` tool was removed; `java.security.acl` and
  `java.security.{Certificate,Identity,IdentityScope,Signer}` are deprecated for removal.
* The `java.se.ee` aggregate and its Java EE/CORBA modules are still present but deprecated for
  removal (they disappear in Java 11): add JAXB/JAX-WS as libraries now.

Java 10 has no preview features (the preview mechanism arrived in Java 12).
