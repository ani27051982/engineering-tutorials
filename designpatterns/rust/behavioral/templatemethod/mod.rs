//! # Template Method
//!
//! [`DataExporter::export`] is the template: it fixes the order of the steps
//! once, for every format:
//!
//! ```text
//! check rows -> open -> header hook -> format_row per row -> footer hook -> close
//! ```
//!
//! An exporter only fills in the steps: [`DataExporter::format_row`] is the
//! primitive operation (no default), [`DataExporter::header_lines`] and
//! [`DataExporter::footer_lines`] are hooks whose default writes nothing. A
//! hook that returns no lines counts as a skipped step and is not logged.
//!
//! Rust has no `final` methods: an implementor *could* override the provided
//! `export`. The provided method therefore only forwards to the free function
//! [`run_template`], which is where the algorithm lives and which no
//! implementor can change. Results match
//! `designpatterns/fixtures/regression/templatemethod.json`.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// What can go wrong when building an exporter or exporting rows.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ExportError {
    /// An exporter needs at least one column.
    NoColumns,
    /// Row `row` (counting from 1) has `found` cells instead of `expected`.
    RowWidth {
        /// 1-based row number.
        row: usize,
        /// Number of columns.
        expected: usize,
        /// Number of cells in the row.
        found: usize,
    },
    /// [`create_exporter`] does not know this format name.
    UnknownFormat(String),
}

impl fmt::Display for ExportError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            ExportError::NoColumns => write!(f, "at least one column is required"),
            ExportError::RowWidth {
                row,
                expected,
                found,
            } => write!(f, "row {row} has {found} cells, expected {expected}"),
            ExportError::UnknownFormat(name) => write!(f, "unknown export format {name:?}"),
        }
    }
}

impl std::error::Error for ExportError {}

/// What one [`DataExporter::export`] call produced.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct ExportResult {
    /// Output lines, in order.
    pub lines: Vec<String>,
    /// Steps that ran: `open`, `header`, `row:1`, ..., `footer`, `close`.
    pub steps: Vec<String>,
}

/// The abstract exporter: implementors fill in the steps, the trait owns the order.
pub trait DataExporter {
    /// Column names (never empty: constructors check).
    fn columns(&self) -> &[String];

    /// Header hook. The default writes nothing, so the `header` step is skipped.
    fn header_lines(&self, _columns: &[String]) -> Vec<String> {
        Vec::new()
    }

    /// The primitive operation: one output line for one row.
    fn format_row(&self, row: &[String]) -> String;

    /// Footer hook. The default writes nothing, so the `footer` step is skipped.
    fn footer_lines(&self, _row_count: usize) -> Vec<String> {
        Vec::new()
    }

    /// Runs the template (see [`run_template`]). Do not override this.
    ///
    /// # Errors
    /// [`ExportError::RowWidth`] if a row's length differs from the number of
    /// columns; in that case no step runs at all.
    fn export(&self, rows: &[Vec<String>]) -> Result<ExportResult, ExportError> {
        run_template(self, rows)
    }
}

/// The algorithm itself, outside the trait so that no implementor can change it.
///
/// Every row is checked before `open`: finding a bad row halfway would leave
/// a half-written file behind. Each call builds a fresh result, so an exporter
/// can be reused.
///
/// # Errors
/// [`ExportError::RowWidth`] for a row of the wrong width.
pub fn run_template<E: DataExporter + ?Sized>(
    exporter: &E,
    rows: &[Vec<String>],
) -> Result<ExportResult, ExportError> {
    let expected = exporter.columns().len();
    if let Some((i, row)) = rows.iter().enumerate().find(|(_, r)| r.len() != expected) {
        return Err(ExportError::RowWidth {
            row: i + 1,
            expected,
            found: row.len(),
        });
    }
    let mut result = ExportResult::default();
    // A real exporter would open and close a file here; these steps are fixed.
    result.steps.push("open".into());
    let header = exporter.header_lines(exporter.columns());
    if !header.is_empty() {
        result.steps.push("header".into());
        result.lines.extend(header);
    }
    for (i, row) in rows.iter().enumerate() {
        result.steps.push(format!("row:{}", i + 1));
        result.lines.push(exporter.format_row(row));
    }
    let footer = exporter.footer_lines(rows.len());
    if !footer.is_empty() {
        result.steps.push("footer".into());
        result.lines.extend(footer);
    }
    result.steps.push("close".into());
    Ok(result)
}

fn checked_columns(columns: &[&str]) -> Result<Vec<String>, ExportError> {
    if columns.is_empty() {
        return Err(ExportError::NoColumns);
    }
    Ok(columns.iter().map(|c| c.to_string()).collect())
}

/// Quotes a CSV field the RFC 4180 way when it contains `,`, `"`, CR or LF,
/// doubling the quotes inside: `say "hi"` -> `"say ""hi"""`.
pub fn csv_field(value: &str) -> String {
    if value.contains([',', '"', '\r', '\n']) {
        format!("\"{}\"", value.replace('"', "\"\""))
    } else {
        value.to_string()
    }
}

/// Comma-separated values with an optional header line and no footer.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CsvExporter {
    columns: Vec<String>,
    include_header: bool,
}

impl CsvExporter {
    /// A CSV exporter; `include_header == false` makes the header hook skip.
    ///
    /// # Errors
    /// [`ExportError::NoColumns`] when `columns` is empty.
    pub fn new(columns: &[&str], include_header: bool) -> Result<Self, ExportError> {
        Ok(CsvExporter {
            columns: checked_columns(columns)?,
            include_header,
        })
    }
}

impl DataExporter for CsvExporter {
    fn columns(&self) -> &[String] {
        &self.columns
    }

    fn header_lines(&self, columns: &[String]) -> Vec<String> {
        if self.include_header {
            vec![self.format_row(columns)]
        } else {
            Vec::new()
        }
    }

    fn format_row(&self, row: &[String]) -> String {
        row.iter()
            .map(|v| csv_field(v))
            .collect::<Vec<_>>()
            .join(",")
    }
}

/// Escapes a Markdown table cell: `|` becomes `\|`, a line break `<br>`.
pub fn markdown_cell(value: &str) -> String {
    value.replace('|', "\\|").replace('\n', "<br>")
}

/// A GitHub-style Markdown table with a row-count footer.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MarkdownTableExporter {
    columns: Vec<String>,
}

impl MarkdownTableExporter {
    /// A Markdown table exporter.
    ///
    /// # Errors
    /// [`ExportError::NoColumns`] when `columns` is empty.
    pub fn new(columns: &[&str]) -> Result<Self, ExportError> {
        Ok(MarkdownTableExporter {
            columns: checked_columns(columns)?,
        })
    }
}

fn markdown_line<S: AsRef<str>>(cells: &[S]) -> String {
    let escaped: Vec<String> = cells.iter().map(|c| markdown_cell(c.as_ref())).collect();
    format!("| {} |", escaped.join(" | "))
}

impl DataExporter for MarkdownTableExporter {
    fn columns(&self) -> &[String] {
        &self.columns
    }

    fn header_lines(&self, columns: &[String]) -> Vec<String> {
        vec![
            markdown_line(columns),
            markdown_line(&vec!["---"; columns.len()]),
        ]
    }

    fn format_row(&self, row: &[String]) -> String {
        markdown_line(row)
    }

    fn footer_lines(&self, row_count: usize) -> Vec<String> {
        // The blank line ends the table: in GitHub Markdown a text line right
        // under a table would be read as one more row.
        let unit = if row_count == 1 { "row" } else { "rows" };
        vec![String::new(), format!("_{row_count} {unit}_")]
    }
}

/// Builds an exporter by format name: `"csv"`, `"csv_no_header"` or `"markdown"`.
///
/// ```
/// use designpatterns::behavioral::templatemethod::create_exporter;
/// let csv = create_exporter("csv", &["name", "note"]).unwrap();
/// let out = csv.export(&[vec!["Smith, Ann".into(), "ok".into()]]).unwrap();
/// assert_eq!(out.lines, ["name,note", "\"Smith, Ann\",ok"]);
/// assert_eq!(out.steps, ["open", "header", "row:1", "close"]);
/// ```
///
/// # Errors
/// [`ExportError::UnknownFormat`] or [`ExportError::NoColumns`].
pub fn create_exporter(
    format: &str,
    columns: &[&str],
) -> Result<Box<dyn DataExporter>, ExportError> {
    match format {
        "csv" => Ok(Box::new(CsvExporter::new(columns, true)?)),
        "csv_no_header" => Ok(Box::new(CsvExporter::new(columns, false)?)),
        "markdown" => Ok(Box::new(MarkdownTableExporter::new(columns)?)),
        other => Err(ExportError::UnknownFormat(other.to_string())),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rows(data: &[&[&str]]) -> Vec<Vec<String>> {
        data.iter()
            .map(|r| r.iter().map(|c| c.to_string()).collect())
            .collect()
    }

    #[test]
    fn csv_writes_header_then_rows_in_template_order() {
        let out = CsvExporter::new(&["a", "b"], true)
            .unwrap()
            .export(&rows(&[&["1", "2"], &["3", "4"]]))
            .unwrap();
        assert_eq!(out.lines, ["a,b", "1,2", "3,4"]);
        assert_eq!(out.steps, ["open", "header", "row:1", "row:2", "close"]);
    }

    #[test]
    fn csv_without_header_skips_the_hook_step() {
        let out = CsvExporter::new(&["a"], false)
            .unwrap()
            .export(&rows(&[&["1"]]))
            .unwrap();
        assert_eq!(out.lines, ["1"]);
        assert_eq!(out.steps, ["open", "row:1", "close"]);
    }

    #[test]
    fn csv_field_quoting() {
        assert_eq!(csv_field("plain"), "plain");
        assert_eq!(csv_field(""), "");
        assert_eq!(csv_field(" keep spaces "), " keep spaces ");
        assert_eq!(csv_field("a,b"), "\"a,b\"");
        assert_eq!(csv_field("say \"hi\""), "\"say \"\"hi\"\"\"");
        assert_eq!(csv_field("two\nlines"), "\"two\nlines\"");
        assert_eq!(csv_field("cr\r"), "\"cr\r\"");
    }

    #[test]
    fn markdown_header_separator_rows_and_footer() {
        let out = MarkdownTableExporter::new(&["item", "price"])
            .unwrap()
            .export(&rows(&[&["Book", "1999"], &["Pen", "5"]]))
            .unwrap();
        assert_eq!(
            out.lines,
            [
                "| item | price |",
                "| --- | --- |",
                "| Book | 1999 |",
                "| Pen | 5 |",
                "",
                "_2 rows_"
            ]
        );
        assert_eq!(
            out.steps,
            ["open", "header", "row:1", "row:2", "footer", "close"]
        );
    }

    #[test]
    fn markdown_footer_singular_for_one_row_plural_for_zero() {
        let md = MarkdownTableExporter::new(&["x"]).unwrap();
        assert_eq!(md.footer_lines(1), ["", "_1 row_"]);
        assert_eq!(md.footer_lines(0), ["", "_0 rows_"]);
        let empty = md.export(&[]).unwrap();
        assert_eq!(empty.steps, ["open", "header", "footer", "close"]);
    }

    #[test]
    fn markdown_cell_escapes_pipe_then_line_break() {
        assert_eq!(markdown_cell("a|b"), "a\\|b");
        assert_eq!(markdown_cell("x\ny"), "x<br>y");
    }

    #[test]
    fn exporter_can_be_reused_and_each_export_starts_fresh() {
        let csv = CsvExporter::new(&["a"], true).unwrap();
        let first = csv.export(&rows(&[&["1"]])).unwrap();
        let second = csv.export(&rows(&[&["2"]])).unwrap();
        assert_eq!(first.lines, ["a", "1"]);
        assert_eq!(second.lines, ["a", "2"]);
    }

    #[test]
    fn row_width_mismatch_names_the_row() {
        let err = CsvExporter::new(&["a", "b"], true)
            .unwrap()
            .export(&rows(&[&["1", "2"], &["3"]]))
            .unwrap_err();
        assert_eq!(
            err,
            ExportError::RowWidth {
                row: 2,
                expected: 2,
                found: 1
            }
        );
    }

    #[test]
    fn empty_columns_and_unknown_format_are_errors() {
        assert_eq!(CsvExporter::new(&[], true), Err(ExportError::NoColumns));
        assert_eq!(MarkdownTableExporter::new(&[]), Err(ExportError::NoColumns));
        assert!(matches!(
            create_exporter("xml", &["a"]),
            Err(ExportError::UnknownFormat(f)) if f == "xml"
        ));
        assert!(matches!(
            create_exporter("csv", &[]),
            Err(ExportError::NoColumns)
        ));
    }

    #[test]
    fn factory_maps_format_names() {
        let data = rows(&[&["1"]]);
        let steps = |f: &str| {
            create_exporter(f, &["a"])
                .unwrap()
                .export(&data)
                .unwrap()
                .steps
        };
        assert_eq!(steps("csv"), ["open", "header", "row:1", "close"]);
        assert_eq!(steps("csv_no_header"), ["open", "row:1", "close"]);
        assert_eq!(
            steps("markdown"),
            ["open", "header", "row:1", "footer", "close"]
        );
    }

    /// A new format only fills in the steps; the order comes for free.
    struct TsvExporter {
        columns: Vec<String>,
    }

    impl DataExporter for TsvExporter {
        fn columns(&self) -> &[String] {
            &self.columns
        }
        fn format_row(&self, row: &[String]) -> String {
            row.join("\t")
        }
    }

    #[test]
    fn a_new_format_only_fills_in_the_primitive_step() {
        let tsv = TsvExporter {
            columns: vec!["a".into(), "b".into()],
        };
        let out = tsv.export(&rows(&[&["1", "2"]])).unwrap();
        assert_eq!(out.lines, ["1\t2"]);
        assert_eq!(out.steps, ["open", "row:1", "close"]);
    }

    #[test]
    fn errors_display_a_message() {
        assert_eq!(
            ExportError::RowWidth {
                row: 3,
                expected: 2,
                found: 1
            }
            .to_string(),
            "row 3 has 1 cells, expected 2"
        );
    }
}
