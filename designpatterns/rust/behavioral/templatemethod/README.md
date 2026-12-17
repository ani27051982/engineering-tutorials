# Template Method (Rust)

**Concept.** One method fixes the order of the steps of an algorithm; the
implementors only fill in the steps. `DataExporter::export(rows)` always runs
the same sequence; `CsvExporter` and `MarkdownTableExporter` only say what a
header, a row and a footer look like.

Results match `fixtures/regression/templatemethod.json`.

## How it works

```text
export(rows)  ->  run_template(self, rows)     <- the algorithm, a free function
  check every row's width                       (before anything is written)
  open                                          fixed step
  header_lines(columns)       hook, default vec![]  -> "header" step only if it returns lines
  format_row(row) per row     required method        -> "row:1", "row:2", ...
  footer_lines(row_count)     hook, default vec![]  -> "footer" step only if it returns lines
  close                                         fixed step
```

The trait plays the abstract class: a required method is the primitive
operation, a provided method with a do-nothing body is a hook. Rust has no
`final`, so an implementor *could* override the provided `export`; that is
why the algorithm itself lives in the free function `run_template`, which no
implementor can change, and `export` only forwards to it.

* CSV quotes a value containing `,`, `"`, CR or LF and doubles its quotes
  (RFC 4180). `include_header == false` makes the header hook return nothing.
* Markdown writes `| a | b |`, a `| --- | --- |` separator, escapes `|` as
  `\|` and line breaks as `<br>`, and ends with a blank line and `_N rows_`.

## When to use

* Several variants of one procedure share the order of their steps and differ
  only in some of them (exporters, report generators, set-up/tear-down).
* One place must guarantee the invariant parts (validate first, always
  close) so no variant can forget them.

## Trade-offs

* Pro: the algorithm and its guarantees live in one place; a new format is a
  small type (the unit tests add a TSV exporter with one required method).
* Pro: hooks are optional extension points with safe defaults.
* Con: the flow is split between the trait and each implementor.
* Rust: passing the steps as closures (`fn export(rows, format_row: impl Fn(..))`)
  is the lighter alternative when there is only one step to vary.

## API

| Item | Meaning |
|---|---|
| `trait DataExporter { columns(), header_lines(), format_row(), footer_lines(), export() }` | the abstract exporter |
| `run_template(&exporter, rows) -> Result<ExportResult, ExportError>` | the algorithm |
| `CsvExporter::new(columns, include_header)?`, `MarkdownTableExporter::new(columns)?` | the two formats |
| `ExportResult { lines, steps }` | output lines and the log of steps that ran |
| `create_exporter(format, columns)? -> Box<dyn DataExporter>` | `"csv"`, `"csv_no_header"`, `"markdown"` |
| `ExportError::{NoColumns, RowWidth { row, expected, found }, UnknownFormat}` | errors |
| `csv_field(value)`, `markdown_cell(value)` | the escaping helpers |

## Usage

```rust
use designpatterns::behavioral::templatemethod::{CsvExporter, DataExporter};

let csv = CsvExporter::new(&["name", "note"], true).unwrap();
let out = csv.export(&[vec!["Smith, Ann".into(), "ok".into()]]).unwrap();
assert_eq!(out.lines, ["name,note", "\"Smith, Ann\",ok"]);
assert_eq!(out.steps, ["open", "header", "row:1", "close"]);
```

## Common mistakes

* Overriding `export` in an implementor, which throws away the guarantees the
  template exists for.
* Validating inside the row loop: the header and the first rows are already
  written when the bad row is found.
* Quoting a CSV value without doubling the quotes inside it.
* Making every step a required method: steps most formats do not need should
  be hooks with a default body.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example behavioral_templatemethod
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
