//! Runnable demo of the Template Method lesson: `DataExporter::export` fixes
//! the order of the steps; CSV and Markdown exporters fill in the steps.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example behavioral_templatemethod
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::behavioral::templatemethod::{
    create_exporter, CsvExporter, DataExporter, ExportError, ExportResult,
};

/// Exports the same rows as CSV (with and without a header) and as Markdown,
/// prints the steps the template ran, and shows its validation errors.
fn main() {
    println!("== Template Method (DataExporter) ==");

    let rows = vec![
        vec!["Smith, Ann".to_string(), "ok".to_string()],
        vec!["Bob".to_string(), "pipe | here".to_string()],
    ];

    let print = |label: &str, r: Result<ExportResult, ExportError>| match r {
        Ok(out) => {
            println!("{label} -> steps {:?}", out.steps);
            for line in out.lines {
                println!("  {line}");
            }
        }
        Err(e) => println!("{label} -> error: {e}"),
    };

    match CsvExporter::new(&["name", "note"], true) {
        // CSV quotes the field that contains a comma.
        Ok(csv) => print("csv with header", csv.export(&rows)),
        Err(e) => println!("CsvExporter::new -> error: {e}"),
    }
    match CsvExporter::new(&["name", "note"], false) {
        // The header hook is skipped, but the template still runs the other steps.
        Ok(csv) => print("csv without header", csv.export(&rows)),
        Err(e) => println!("CsvExporter::new -> error: {e}"),
    }
    match create_exporter("markdown", &["name", "note"]) {
        Ok(md) => print("markdown", md.export(&rows)),
        Err(e) => println!("create_exporter(markdown) -> error: {e}"),
    }

    // Edge case: no rows still produces the header and the open/close steps.
    if let Ok(md) = create_exporter("markdown", &["name"]) {
        print("markdown, no rows", md.export(&[]));
    }

    // Error paths: the template checks every row before writing anything.
    if let Ok(csv) = CsvExporter::new(&["a", "b"], true) {
        print(
            "csv, short row",
            csv.export(&[vec!["only one".to_string()]]),
        );
    }
    match create_exporter("xml", &["a"]) {
        Ok(_) => println!("create_exporter(\"xml\") -> unexpected ok"),
        Err(e) => println!("create_exporter(\"xml\") -> error: {e}"),
    }
    match CsvExporter::new(&[], true) {
        Ok(_) => println!("CsvExporter::new(no columns) -> unexpected ok"),
        Err(e) => println!("CsvExporter::new(no columns) -> error: {e}"),
    }
}
