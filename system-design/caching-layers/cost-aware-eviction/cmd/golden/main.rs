//! Regenerates the regression golden files.
//!
//! ```text
//! cargo run --example golden            # writes tests/regression/golden/*.json
//! cargo run --example golden -- DIR     # writes somewhere else
//! ```
//!
//! Run it only when a behaviour change is intended, then review the diff.
//!
//! Author: Animesh Kumar Dubey

#[path = "../../internal/scenarios.rs"]
mod scenarios;

use std::path::PathBuf;

fn main() {
    let committed = concat!(env!("CARGO_MANIFEST_DIR"), "/tests/regression/golden");
    let out = PathBuf::from(std::env::args().nth(1).unwrap_or(committed.into()));
    std::fs::create_dir_all(&out).expect("create the output directory");
    for (name, value) in scenarios::all() {
        let path = out.join(format!("{name}.json"));
        let text = serde_json::to_string_pretty(&value).expect("serialise") + "\n";
        std::fs::write(&path, text).expect("write a golden file");
        println!("wrote {}", path.display());
    }
}
