# Template Method

Package `behavioral.templatemethod` · tests: `tests/unit/behavioral/templatemethod/`, plus the integration and regression suites.

## How to run

`DataExporter.java` has a `main` that runs this lesson on a small example and prints one line per step: the same `export` skeleton (open, header, rows, footer, close) runs for CSV, CSV without a header and a Markdown table; each subclass only fills in its steps. Shows CSV quoting, the steps recorded, and a row of the wrong width.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=behavioral.templatemethod.DataExporter
# or without make:
mvn -q compile && java -cp target/classes behavioral.templatemethod.DataExporter
```

## Concept
Fixes the steps of an algorithm in a base class and lets subclasses fill in the steps. `DataExporter.export(rows)` is the template method (`final`); `CsvExporter` and `MarkdownTableExporter` only say what a header, a row and a footer look like. Behaviour matches `templatemethod.json`.

## How it works
```
export(rows)                     final: the template method
  check every row's width        before anything is written
  open                           fixed (private)
  headerLines(columns)           hook, default List.of() -> "header" step only if it returns lines
  formatRow(row) per row         primitive operation (abstract) -> "row:1", "row:2", ...
  footerLines(rowCount)          hook, default List.of() -> "footer" step only if it returns lines
  close                          fixed (private)
```
`export` returns an `ExportResult(lines, steps)`; `steps` logs the steps that ran, so the fixed order is visible.

- CSV (RFC 4180): a value containing `,`, `"`, CR or LF is quoted and its quotes doubled. `new CsvExporter(columns, false)` makes the header hook return nothing.
- Markdown: `| a | b |` lines, a `| --- | --- |` separator, `|` escaped as `\|`, line breaks as `<br>`, and a footer of a blank line plus `_N rows_` (`_1 row_`).

## When to use it
- Several variants of one procedure share the order of their steps and differ in some of them (exporters, report generators, set-up/run/tear-down).
- The base class must guarantee the invariant parts (validate first, always close) so that no subclass can forget them.

## Trade-offs
| Pro | Con |
|---|---|
| Algorithm and guarantees in one place; `export` is `final` | Inheritance couples every format to the base class |
| A new format is a small subclass (see `TsvExporter` in the unit test) | The flow is split between base class and subclass |
| Hooks are optional extension points with safe defaults | Strategy (pass the steps in as objects) is the composition-based alternative |

## API
| Member | Meaning |
|---|---|
| `DataExporter(columns)` (protected) | empty columns: `ExportException` |
| `export(rows)` | `final`; a row of the wrong width: `ExportException`, nothing written |
| `formatRow(row)` | primitive operation, `protected abstract` |
| `headerLines(columns)`, `footerLines(rowCount)` | hooks, `protected`, default `List.of()` |
| `CsvExporter(columns)`, `CsvExporter(columns, includeHeader)`, `CsvExporter.csvField(value)` | CSV |
| `MarkdownTableExporter(columns)`, `MarkdownTableExporter.markdownCell(value)` | Markdown table |
| `ExportResult(lines, steps)` | immutable record |
| `DataExporters.create(format, columns)` | `csv`, `csv_no_header`, `markdown`; otherwise `ExportException` |

## Usage
```java
ExportResult result = new CsvExporter(List.of("name", "note")).export(List.of(List.of("Smith, Ann", "ok")));
result.lines(); // [name,note, "Smith, Ann",ok]
result.steps(); // [open, header, row:1, close]
```

## Common mistakes
- Leaving the template method overridable, so a subclass can skip validation or `close`.
- Validating inside the row loop: the header and the first rows are already written when the bad row is found.
- Quoting a CSV value without doubling the quotes inside it.
- Making every step abstract: steps most formats do not need should be hooks with a do-nothing default.
