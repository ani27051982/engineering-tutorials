# Template Method (Go)

**What it is.** One function fixes the order of the steps of an algorithm;
the variants only fill in the steps. `DataExporter.Export(rows)` always runs
the same sequence; `CSVFormat` and `MarkdownTableFormat` only say what a
header, a row and a footer look like.

Results match `fixtures/regression/templatemethod.json`.

## How it works

```text
(*DataExporter).Export(rows)       <- the template, a method of the struct, not of the format
  check every row's width          (before anything is written)
  open                             fixed step
  format.HeaderLines(columns)      hook, BaseFormat returns nil -> "header" step only if it returns lines
  format.FormatRow(row) per row    primitive operation (no default) -> "row:1", "row:2", ...
  format.FooterLines(rowCount)     hook, BaseFormat returns nil -> "footer" step only if it returns lines
  close                            fixed step
```

Go has no inheritance, so the classic "abstract class with abstract and hook
methods" becomes two parts:

* `DataExporter` (a struct) owns `Export`. A format cannot override it, so it
  cannot reorder or skip the fixed steps.
* `ExportFormat` (an interface) lists the steps. Embedding `BaseFormat` gives
  a format the "write nothing" hooks, Go's way of inheriting a default.

`Export` returns `ExportResult{Lines, Steps}`; `Steps` is the log of the steps
that ran, so a test can see that the order never changes.

* CSV quotes a value containing `,`, `"`, CR or LF and doubles its quotes
  (RFC 4180). `IncludeHeader: false` makes the header hook return nothing.
* Markdown writes `| a | b |`, a `| --- | --- |` separator, escapes `|` as
  `\|` and line breaks as `<br>`, and ends with a blank line and `_N rows_`.

## When to use it

* Several variants of one procedure share the order of their steps and differ
  only in some of them (exporters, report generators, set-up/tear-down).
* You want one place to guarantee the invariant parts (validate first,
  always close) so no variant can forget them.

## Trade-offs

* Pro: the algorithm and its guarantees live in one place; a new format is a
  small type (the unit tests add a TSV format in a few lines).
* Pro: hooks give optional extension points with safe defaults.
* Con: the flow is split between `Export` and the format, harder to read
  than one function.
* Go note: this is really Strategy applied to the steps of one algorithm.
  The two patterns meet in Go because composition is the only option; the
  template-method part is that `Export`, not the caller, decides the order.

## API

```go
var ErrNoColumns, ErrRowWidth, ErrUnknownFormat error

type ExportFormat interface {
    HeaderLines(columns []string) []string
    FormatRow(row []string) string
    FooterLines(rowCount int) []string
}
type BaseFormat struct{}                       // default hooks: nil, nil
type ExportResult struct { Lines, Steps []string }

func NewDataExporter(columns []string, f ExportFormat) (*DataExporter, error)
func (e *DataExporter) Export(rows [][]string) (ExportResult, error)
func (e *DataExporter) Columns() []string

type CSVFormat struct { BaseFormat; IncludeHeader bool }
type MarkdownTableFormat struct{ BaseFormat }
func NewCSVExporter(columns []string, includeHeader bool) (*DataExporter, error)
func NewMarkdownTableExporter(columns []string) (*DataExporter, error)
func NewExporter(format string, columns []string) (*DataExporter, error) // "csv", "csv_no_header", "markdown"
func CSVField(value string) string
func MarkdownCell(value string) string
```

## Usage

```go
e, _ := templatemethod.NewCSVExporter([]string{"name", "note"}, true)
res, _ := e.Export([][]string{{"Smith, Ann", "ok"}})
// res.Lines == ["name,note", `"Smith, Ann",ok`]
// res.Steps == ["open", "header", "row:1", "close"]
```

## Common mistakes

* Letting the format drive the loop (a `Write(rows)` method on the format):
  then every format re-implements the order and the guarantees.
* Validating inside the row loop: the header and the first rows are already
  written when the bad row is found.
* Quoting a CSV value without doubling the quotes inside it.
* Forgetting to embed `BaseFormat` and writing empty hooks in every format.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./behavioral/templatemethod/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
