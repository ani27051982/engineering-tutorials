# Template Method (Node.js)

**What it is.** A base class fixes the steps of an algorithm; subclasses fill
in the steps. `DataExporter#export(rows)` always runs the same sequence;
`CsvExporter` and `MarkdownTableExporter` only say what a header, a row and a
footer look like. Matches `fixtures/regression/templatemethod.json`.

## How it works

```
export(rows)                      the template method (subclasses may not override it)
  check every row's width         before anything is written
  open                            fixed (module-private function)
  headerLines(columns)            hook, default []  -> "header" step only if it returns lines
  formatRow(row) for each row     primitive operation -> "row:1", "row:2", ...
  footerLines(rowCount)           hook, default []  -> "footer" step only if it returns lines
  close                           fixed (module-private function)
```

`export` returns a frozen `{lines, steps}`; `steps` logs what ran.

- CSV (RFC 4180): a value containing `,`, `"`, CR or LF is quoted and its
  quotes doubled. `new CsvExporter(columns, {includeHeader: false})` makes the
  header hook return nothing.
- Markdown: `| a | b |` lines, a `| --- | --- |` separator, `|` escaped as
  `\|`, line breaks as `<br>`, and a footer of a blank line plus `_N rows_`.

JavaScript has no `final`, so the `DataExporter` constructor throws a
`TypeError` when a subclass overrides `export`, and `new DataExporter()` is
refused because the class is abstract.

**When to use it.** Several variants of one procedure share the order of
their steps and differ in some of them (exporters, reports, set-up/run/
tear-down), and the base class must guarantee the invariant parts (validate
first, always close).

## Trade-offs

- **Pro:** the algorithm and its guarantees live in one place; a new format
  is a small subclass (`TsvExporter` in the unit test overrides one method).
- **Pro:** hooks are optional extension points with safe defaults.
- **Con:** inheritance couples every format to the base class.
- **Con:** the flow is split between base class and subclass. Passing the
  steps in as functions (Strategy) is the composition-based alternative and
  very natural in JavaScript.

## API

| Member | Description |
|---|---|
| `new CsvExporter(columns, {includeHeader = true})` | CSV exporter |
| `new MarkdownTableExporter(columns)` | Markdown table exporter |
| `exporter.export(rows)` | `{lines, steps}`; a row of the wrong width throws `ExportError`, nothing written |
| `exporter.columns` | frozen column names |
| `formatRow(row)` / `headerLines(columns)` / `footerLines(rowCount)` | what a subclass overrides |
| `createExporter(format, columns)` | `'csv'`, `'csv_no_header'`, `'markdown'`; otherwise `ExportError` |
| `csvField(value)`, `markdownCell(value)` | the escaping helpers |
| `ExportError` | empty columns, wrong width, unknown format |

## Usage

```js
const { lines, steps } = new CsvExporter(['name', 'note']).export([['Smith, Ann', 'ok']]);
// lines: ['name,note', '"Smith, Ann",ok']
// steps: ['open', 'header', 'row:1', 'close']
```

## Common mistakes

- Overriding the template in a subclass, which throws away its guarantees.
- Validating inside the row loop: the header and the first rows are already
  written when the bad row is found.
- Quoting a CSV value without doubling the quotes inside it.
- Making every step abstract instead of giving optional steps a do-nothing
  default.

## How to run

`data-exporter.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node behavioral/templatemethod/data-exporter.js
```
