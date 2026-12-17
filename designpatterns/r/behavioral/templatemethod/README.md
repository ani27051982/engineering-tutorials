# Template Method (R)

**What it is.** One method fixes the order of the steps of an algorithm; the
subclasses only fill in the steps. `DataExporter$export(rows)` always runs the
same sequence; `CsvExporter` and `MarkdownTableExporter` only say what a
header, a row and a footer look like.

Results match `fixtures/regression/templatemethod.json`.

## How it works

```text
export(rows)                       <- the template method, never overridden
  check every row's width          (before anything is written)
  open                             fixed step
  header_lines(columns)            hook, default character(0) -> "header" step only if it returns lines
  format_row(row) for each row     primitive operation (abstract) -> "row:1", "row:2", ...
  footer_lines(row_count)          hook, default character(0) -> "footer" step only if it returns lines
  close                            fixed step
```

`export` returns `list(lines = <character>, steps = <character>)`; `steps` is
the log of the steps that ran, so a test can see the order never changes.
Subclasses are R6 classes with `inherit = DataExporter`.

* CSV quotes a value containing `,`, `"`, CR or LF and doubles its quotes
  (RFC 4180). `include_header = FALSE` makes the header hook return nothing.
* Markdown writes `| a | b |`, a `| --- | --- |` separator, escapes `|` as
  `\|` and line breaks as `<br>`, and ends with a blank line and `_N rows_`.

## When to use it

* Several variants of one procedure share the order of their steps and differ
  only in some of them (exporters, report generators, set-up/tear-down).
* One place must guarantee the invariant parts (validate first, always close)
  so no variant can forget them.

## Trade-offs

| Pros | Cons |
|---|---|
| The algorithm and its guarantees live in one place | Inheritance couples every subclass to the base class |
| A new format is a small subclass (the unit tests add TSV with one method) | The flow is split between base and subclass |
| Hooks are optional extension points with safe defaults | R6 has no `final`: a subclass *can* override `export()` |

R note: passing the steps as functions (`export(rows, format_row = function(row) ...)`)
is the lighter, functional alternative when only one step varies.

## Public API

| Member | Meaning |
|---|---|
| `DataExporter$new(columns)` | abstract base; empty `columns` signals `no_columns_error` |
| `$export(rows)` | the template; `rows` is a list of character vectors (or lists of strings); a wrong width signals `row_width_error` |
| `$format_row(row)` | primitive operation, abstract |
| `$header_lines(columns)`, `$footer_lines(row_count)` | hooks, default `character(0)` |
| `CsvExporter$new(columns, include_header = TRUE)` | CSV |
| `MarkdownTableExporter$new(columns)` | Markdown table with footer |
| `create_exporter(format, columns)` | `"csv"`, `"csv_no_header"`, `"markdown"`; else `unknown_format_error` |
| `csv_field(value)`, `markdown_cell(value)` | vectorised escaping helpers |

Every error also carries the class `export_error`.

## Usage

```r
source("load_all.R")
out <- CsvExporter$new(c("name", "note"))$export(list(c("Smith, Ann", "ok")))
out$lines  # "name,note"  "\"Smith, Ann\",ok"
out$steps  # "open" "header" "row:1" "close"
```

## Common mistakes

* Overriding `export()` in a subclass, which throws away the guarantees the
  template exists for.
* Validating inside the row loop: the header and the first rows are already
  written when the bad row is found.
* Quoting a CSV value without doubling the quotes inside it.
* `gsub("|", "\\|", x)` without `fixed = TRUE`: `|` is a regex alternation.

## How to run

`templatemethod.R` ends with a demo that exercises this lesson and prints each step; it
sits in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as
a script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript behavioral/templatemethod/templatemethod.R
```
