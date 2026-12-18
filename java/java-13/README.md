# Java 13: what's new

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java-versions--java-13.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java-versions.yml)

Author: Animesh Kumar Dubey

> **Released:** 17 September 2019 · **LTS:** no (six-month feature release, superseded by Java 14)
> · **JDK for this folder:** exactly 13 (see `.java-version`; the preview code needs it)

Java 13 is a small release whose headline is a second round of language previews: **text blocks**
(JEP 355, first preview) and **switch expressions with `yield`** (JEP 354, second preview, which
replaced Java 12's `break value`). Around them come a handful of useful APIs (zip file systems from
a `Path`, absolute bulk `ByteBuffer` access, namespace-aware XML factories, the new Japanese era
Reiwa), the three `String` helpers that accompany text blocks, and JVM work: dynamic CDS archives,
ZGC returning memory to the OS, and a rewrite of the 20-year-old `Socket` implementation.

Every feature has a package under `src/main/java/com/tutorials/java13` with a runnable `demo`,
unit tests in `tests/unit` and a golden output in `tests/regression/golden`.

## Features

| Feature | JEP / API | Status | Package | Tests |
|---|---|---|---|---|
| Text blocks | JEP 355 | **Preview** (1st preview) | `textblocks` | `TextBlocksExampleTest`, `OrderTemplatesPreviewIntegrationTest`, `PreviewGoldenOutputTest`, `PreviewBehaviourRegressionTest` |
| Switch expressions with `yield` | JEP 354 | **Preview** (2nd preview) | `switchexpressions` | `SwitchYieldExampleTest`, `OrderTemplatesPreviewIntegrationTest`, `PreviewGoldenOutputTest`, `PreviewBehaviourRegressionTest` |
| `String.stripIndent`, `translateEscapes`, `formatted` | API (deprecated for removal until 15) | Standard API tied to a preview | `textblockapi` | `TextBlockStringMethodsExampleTest`, `ReportBundleIntegrationTest`, `BehaviourRegressionTest` |
| `FileSystems.newFileSystem(Path)` and `(Path, Map)` | API | Standard | `zipfs` | `ZipFileSystemExampleTest`, `ReportBundleIntegrationTest`, `BehaviourRegressionTest` |
| `ByteBuffer` absolute bulk `get`/`put`, `slice(index, length)` | API | Standard | `bytebuffer` | `ByteBufferBulkExampleTest`, `ReportBundleIntegrationTest`, `BehaviourRegressionTest` |
| `DocumentBuilderFactory.newDefaultNSInstance` / `newNSInstance` | API | Standard | `xml` | `NamespaceAwareXmlExampleTest`, `ReportBundleIntegrationTest`, `BehaviourRegressionTest` |
| Japanese era Reiwa (`JapaneseEra.REIWA`), Unicode 12.1 | API / data | Standard | `reiwa` | `ReiwaEraExampleTest`, `BehaviourRegressionTest` |
| Reimplement the legacy Socket API | JEP 353 | JVM / implementation (no new API) | `socket` | `LegacySocketExampleTest`, `JvmFeaturesIntegrationTest` |
| Dynamic CDS archives | JEP 350 | JVM / tooling | `jvm` + `samples/cds` | `JvmFeaturesExampleTest`, `JvmFeaturesIntegrationTest` |
| ZGC: uncommit unused memory | JEP 351 | JVM / tooling (ZGC still experimental) | `jvm` | `JvmFeaturesExampleTest`, `JvmFeaturesIntegrationTest` |

## Text blocks (JEP 355, PREVIEW)

**What it is.** A multi-line string literal: `"""`, a line break, the content, and a closing
`"""`. The compiler normalises line endings to `\n`, strips the *incidental* indentation (the
common leading white space of all lines, the closing-delimiter line included) and trailing spaces,
and only then translates escape sequences.

**The problem it solves.** Embedded JSON, SQL, HTML or XML written as `"line\n" + "line\n"` with
escaped quotes is hard to read and easy to break.

```java
String json = """
    {
      "name": "Java 13",
      "preview": ["text blocks", "switch expressions"]
    }
    """;                         // closing delimiter on its own line: string ends with \n

String sql = """
    SELECT id, name
    FROM customers
    WHERE country = 'IN'""";     // delimiter right after the text: no trailing \n
```

**When to use it.** Any literal that spans lines: queries, templates, test fixtures, messages.

**Common mistakes.**
- Writing content on the opening line (`"""hello"""`): it does not compile, the opening `"""` must
  be followed by a line break.
- Not noticing that the closing delimiter decides the trailing newline and, when moved left, the
  indentation baseline (`indentedByDelimiter()` keeps two spaces on every line).
- Expecting trailing spaces to survive: they are stripped. Java 13 has no `\s` escape (that came in
  Java 14's second preview); use `\040` if you must keep one.
- Forgetting that text blocks are a preview in 13: `--enable-preview` on javac *and* java.

## Switch expressions with `yield` (JEP 354, PREVIEW)

**What it is.** The switch expressions of Java 12 (arrow labels, several labels per case,
`switch` as an expression that must be exhaustive), with one change: a block or a colon-style
group hands back its value with the new statement `yield value;` instead of `break value;`.

**The problem it solves.** Overloading `break` (which also leaves loops and labelled blocks)
confused readers and tools. `yield` makes "this is the value of the switch" explicit.

```java
int price = switch (size) {
    case S, M -> 1500;
    case L -> 1700;
    case XL -> {
        int base = 1900;
        yield member ? base - 200 : base;   // Java 12 wrote: break base;
    }
};

String text = switch (status) {             // colon style also works, and still falls through
    case 301:
    case 302:
        yield "Redirect";
    default:
        yield "Other";
};
```

**When to use it.** Whenever a switch computes a value; arrow labels whenever fall-through would be
a bug.

**Common mistakes.**
- Using `break value` (Java 12 syntax) or `return` inside a switch expression: compile errors.
- Leaving a colon group without `yield` or `throw`: compile error, the expression needs a value.
- Calling your own method named `yield` without a qualifier: `yield` is a restricted identifier now
  (a *variable* named `yield` still compiles; `countYield()` shows it).

## `String.stripIndent`, `translateEscapes`, `formatted`

**What it is.** The run-time versions of what the compiler does to a text block:
`stripIndent()` removes incidental indentation and trailing spaces, `translateEscapes()` turns
`\t`, `\n`, octal escapes written as characters into the real characters, and
`formatted(args)` is `String.format(this, args)` as an instance method.

```java
"    <ul>\n      <li>one</li>\n    </ul>\n    ".stripIndent();  // "<ul>\n  <li>one</li>\n</ul>\n"
"col1\\tcol2".translateEscapes();                              // "col1<TAB>col2"
"%s has %d previews".formatted("Java 13", 2);
```

**When to use it.** Text read from files or databases that should get text-block treatment;
`formatted` at the end of a text block template.

**Common mistakes.**
- They are `@Deprecated(forRemoval = true)` in 13 (and 14) because they belong to a preview
  feature; this example suppresses the `removal` warning on purpose. Java 15 made them permanent.
- `stripIndent` counts a blank *last* line, as text blocks do: `"  a\n  b\n"` keeps its indentation
  because the empty line after the final `\n` has zero indentation (pinned in
  `BehaviourRegressionTest.stripIndentCountsABlankLastLine`).
- `translateEscapes` rejects unknown escapes such as `\q` with `IllegalArgumentException`, and does
  not handle `\u` escapes.
- `formatted` uses the default locale, like `String.format` (`%f` prints `12,5` in Germany).

## Zip file systems from a `Path`

**What it is.** `FileSystems.newFileSystem(Path)` and `newFileSystem(Path, Map)` open a zip or jar
as a `FileSystem`, so ordinary `Files` calls read and write entries. Before 13 you needed a
`jar:file:` URI or a `ClassLoader` argument.

```java
try (FileSystem zip = FileSystems.newFileSystem(path, Map.of("create", "true"))) {
    Files.writeString(zip.getPath("docs/readme.txt"), "hello");   // written when closed
}
try (FileSystem zip = FileSystems.newFileSystem(path)) {
    String text = Files.readString(zip.getPath("docs/readme.txt"));
}
```

**When to use it.** Building or patching archives (reports, exports, jar manipulation) without a
temporary directory.

**Common mistakes.** Forgetting to close the file system (changes are written on `close()`);
expecting a missing archive to be created without `"create" = "true"`; and the source
incompatibility of this release: `FileSystems.newFileSystem(path, null)` no longer compiles
(ambiguous between the `ClassLoader` and the `Map` overloads), so cast the `null`.

## `ByteBuffer` absolute bulk get/put and `slice(index, length)`

**What it is.** `get(int index, byte[] dst)`, `put(int index, byte[] src)` and their offset/length
forms read and write a range at a fixed index **without moving the position**; `slice(int index,
int length)` makes a view of a range regardless of the position.

```java
byte[] payload = new byte[7];
buffer.get(6, payload);           // position unchanged
buffer.put(0, header);            // overwrite the header in place
ByteBuffer view = buffer.slice(6, 7);
```

**When to use it.** Binary formats with fields at fixed offsets (headers, records), and code that
shares one buffer between readers.

**Common mistakes.** Absolute ranges are checked against the **limit**, not the capacity
(`IndexOutOfBoundsException`); a slice shares content with the original, so writes go through.

## Namespace-aware XML factories

**What it is.** `DocumentBuilderFactory.newDefaultNSInstance()`, `newNSInstance()` and
`newNSInstance(className, loader)` return factories that are namespace aware from the start (the
same three methods exist on `SAXParserFactory`).

```java
Document doc = DocumentBuilderFactory.newDefaultNSInstance().newDocumentBuilder().parse(in);
doc.getElementsByTagNameNS("urn:tutorial:inventory", "item");   // finds the prefixed elements
```

**When to use it.** Any XML with namespaces (SOAP, XHTML, Maven POMs, Office files).

**Common mistakes.** Still calling `newInstance()`: it remains *not* namespace aware, so
`getLocalName()` is `null` and namespace lookups silently find nothing (pinned in
`BehaviourRegressionTest`).

## Japanese era Reiwa and Unicode 12.1

**What it is.** Japan's new era started on 1 May 2019. Java 13 adds the public constant
`JapaneseEra.REIWA` and Unicode 12.1, whose only new character is U+32FF SQUARE ERA NAME REIWA.

```java
JapaneseDate.from(LocalDate.of(2019, 5, 1)).getEra();            // REIWA, year of era 1
DateTimeFormatter.ofPattern("GGGG y-MM-dd", Locale.US)
        .withChronology(JapaneseChronology.INSTANCE).format(date); // "Reiwa 2-01-15"
```

**When to use it.** Japanese calendars and documents. **Common mistakes.** Hard-coding the list of
eras (`JapaneseEra.values()` now has five entries) or assuming era names are only in Japanese.

## Reimplemented Socket API (JEP 353)

**What it is.** `java.net.Socket` and `ServerSocket` now run on `NioSocketImpl` instead of the old
Java/C `PlainSocketImpl`. **The public API is unchanged**: the `socket` example is ordinary socket
code, and the point is that it behaves the same. In Java 13 the old implementation can be chosen
with `-Djdk.net.usePlainSocketImpl=true`; `JvmFeaturesIntegrationTest` runs the demo both ways and
compares the output.

**Common mistakes.** Relying on undocumented quirks of the old implementation (for example
interrupt or close behaviour while another thread is blocked); test with the new default and keep
the property only as a temporary escape hatch (it was removed later).

## JVM / tooling

- **Dynamic CDS archives (JEP 350):** run the app once with `-XX:ArchiveClassesAtExit=app.jsa`, then
  start it with `-XX:SharedArchiveFile=app.jsa` for faster start-up. Only classes from jar files are
  archived, and the dynamic archive sits on top of the JDK's default archive.
  `JvmFeaturesIntegrationTest` compiles `samples/cds/CdsApp.java`, jars it, does both runs and
  checks that the class-load log says `CdsApp source: shared objects file` (skipped when the JDK
  build ships no default archive).
- **ZGC uncommit (JEP 351):** ZGC (experimental in 13, so `-XX:+UnlockExperimentalVMOptions`
  first) gives unused heap memory back to the OS after `-XX:ZUncommitDelay=<seconds>` (default
  300); `-XX:-ZUncommit` turns it off. The integration test starts a JVM with the flags and reads
  the final values from `-XX:+PrintFlagsFinal`.

## How to run

```bash
export JAVA_HOME=/path/to/jdk-13     # exactly 13: the preview code needs it
make test                            # unit + integration + regression
make test-unit
make test-integration
make test-regression
make golden                          # rewrite tests/regression/golden/*.txt

mvn -q compile
java -cp target/classes com.tutorials.java13.zipfs.ZipFileSystemExample
java --enable-preview -cp target/classes com.tutorials.java13.textblocks.TextBlocksExample
java --enable-preview -cp target/classes com.tutorials.java13.switchexpressions.SwitchYieldExample
```

Run the demos from this folder: the CDS example reads `samples/` with a relative path.

### Run the examples

Every class in the table below has its own `main`, which prints the same deterministic demo that
the regression suite compares with `tests/regression/golden/`. From this folder, on the JDK in
`.java-version`:

```bash
make run DEMO=com.tutorials.java13.textblocks.TextBlocksExample   # one example
make run-all      # compile once, then every class in the table; stops at the first failure
make list-mains   # the classes run-all runs
```

Without make, with the JVM flags the test JVM gets from `pom.xml` (the Makefile's `JAVA_FLAGS`):

```bash
mvn -q compile && java --enable-preview -cp target/classes \
     com.tutorials.java13.textblocks.TextBlocksExample
```

### Main class per feature

| Feature | Main class |
|---|---|
| `ByteBuffer` absolute bulk `get`/`put`, `slice(index, length)` | `com.tutorials.java13.bytebuffer.ByteBufferBulkExample` |
| Dynamic CDS archives; ZGC: uncommit unused memory | `com.tutorials.java13.jvm.JvmFeaturesExample` |
| Japanese era Reiwa (`JapaneseEra.REIWA`), Unicode 12.1 | `com.tutorials.java13.reiwa.ReiwaEraExample` |
| Reimplement the legacy Socket API | `com.tutorials.java13.socket.LegacySocketExample` |
| Switch expressions with `yield` | `com.tutorials.java13.switchexpressions.SwitchYieldExample` |
| `String.stripIndent`, `translateEscapes`, `formatted` | `com.tutorials.java13.textblockapi.TextBlockStringMethodsExample` |
| Text blocks | `com.tutorials.java13.textblocks.TextBlocksExample` |
| `DocumentBuilderFactory.newDefaultNSInstance` / `newNSInstance` | `com.tutorials.java13.xml.NamespaceAwareXmlExample` |
| `FileSystems.newFileSystem(Path)` and `(Path, Map)` | `com.tutorials.java13.zipfs.ZipFileSystemExample` |

## Upgrading from Java 12

- **Source incompatibility:** `FileSystems.newFileSystem(path, null)` is now ambiguous; write
  `newFileSystem(path, (ClassLoader) null)` or use the new one-argument form.
- **Switch expressions changed syntax:** code written for Java 12's preview (`break value`) must
  switch to `yield value`. As with any preview, class files compiled with Java 12's
  `--enable-preview` do not run on 13.
- **Socket implementation replaced:** same API; behaviour differences are bugs to report, with
  `-Djdk.net.usePlainSocketImpl=true` as a temporary way back.
- **Removed:** `Runtime.traceInstructions(boolean)` and `Runtime.traceMethodCalls(boolean)` (no-ops
  deprecated for removal since Java 9).
- **Deprecated:** the `-Xverify:none` and `-noverify` launcher options (turning off bytecode
  verification); `String.stripIndent/translateEscapes/formatted` are deprecated for removal only
  because they belong to a preview.
- Locale and Unicode data were updated (CLDR, Unicode 12.1, the Reiwa era), which can change
  formatted Japanese dates and `Character` results for new code points.

## Previews in this release

- **Text blocks, JEP 355, 1st preview** (2nd preview in 14 with the `\s` and line-continuation
  escapes, standard in 15).
- **Switch expressions, JEP 354, 2nd preview** (standard in 14 with exactly this syntax).

Both are compiled with `--enable-preview` and `--release 13` (see `pom.xml`) and run with
`--enable-preview` (surefire `argLine`, and the child JVMs that the integration tests start).
Preview class files only run on the exact JDK that compiled them, so this folder must be built with
JDK 13. The preview code lives in its own packages (`textblocks`, `switchexpressions`) and its own
test classes (`*Preview*`, `TextBlocksExampleTest`, `SwitchYieldExampleTest`).
