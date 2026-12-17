# Template Method

**Fix the steps of an algorithm in a base class; let subclasses fill in the steps.**
`DataExporter.export(rows)` always runs the same sequence; `CsvExporter` and
`MarkdownTableExporter` only say what a header, a row and a footer look like.

Results match `fixtures/regression/templatemethod.json`.

## How it works

```text
export(rows)                       <- the template method, never overridden
  check every row's width          (before anything is written)
  open                             fixed step
  header_lines(columns)            hook, default []  -> "header" step only if it returns lines
  format_row(row) for each row     primitive operation (abstract) -> "row:1", "row:2", ...
  footer_lines(row_count)          hook, default []  -> "footer" step only if it returns lines
  close                            fixed step
```

`export` returns an `ExportResult(lines, steps)`; `steps` is the log of the
steps that ran, so you can see that the order never changes.

* CSV quotes a value containing `,`, `"`, CR or LF and doubles its quotes
  (RFC 4180). `include_header=False` makes the header hook return nothing.
* Markdown writes `| a | b |`, a `| --- | --- |` separator, escapes `|` as
  `\|` and line breaks as `<br>`, and ends with a blank line and `_N rows_`.

## When to use

- Several variants of one procedure share the order of their steps and
  differ only in some of them (exporters, report generators, test fixtures
  with set-up/tear-down, game turns).
- You want the base class to guarantee the invariant parts (validation
  first, always close) so no subclass can forget them.

## Trade-offs

- Pro: the algorithm and its guarantees live in one place; a new format is a
  small subclass (`TsvExporter` in the unit tests is three lines).
- Pro: hooks give optional extension points with safe defaults.
- Con: inheritance couples subclasses to the base class; a change to the
  template affects every subclass.
- Con: the flow is split between base and subclass, harder to read than one
  function. Strategy (pass the steps in as objects) is the composition-based
  alternative; Python also lets you pass plain functions.

## API

| Member | Meaning |
|---|---|
| `DataExporter(columns)` | abstract; empty `columns` raises `ExportError` |
| `.export(rows) -> ExportResult` | the template; a row of the wrong width raises `ExportError` |
| `.format_row(row)` | primitive operation, abstract |
| `.header_lines(columns)`, `.footer_lines(row_count)` | hooks, default `[]` |
| `CsvExporter(columns, include_header=True)` | CSV |
| `MarkdownTableExporter(columns)` | Markdown table with footer |
| `ExportResult` | frozen: `lines`, `steps` (tuples) |
| `create_exporter(format, columns)` | `"csv"`, `"csv_no_header"`, `"markdown"`; else `ExportError` |
| `csv_field(value)`, `markdown_cell(value)` | the escaping helpers |

## Usage

```python
from behavioral.templatemethod import CsvExporter

result = CsvExporter(["name", "note"]).export([["Smith, Ann", "ok"]])
assert result.lines == ("name,note", '"Smith, Ann",ok')
assert result.steps == ("open", "header", "row:1", "close")
```

## Common mistakes

- Overriding `export` in a subclass, which throws away the guarantees the
  template exists for.
- Validating inside the row loop: the header and the first rows are already
  written when the bad row is found.
- Quoting a CSV value without doubling the quotes inside it.
- Making every step abstract: steps most formats do not need should be hooks
  with a do-nothing default.

## How to run

The `main()` at the end of [exporter.py](exporter.py) is a runnable demo (the
same rows through the CSV and Markdown exporters, and the steps the template
ran); run it from the language folder:

```bash
cd designpatterns/python
python3 -m behavioral.templatemethod.exporter
```
