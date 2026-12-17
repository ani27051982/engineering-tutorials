//! Regenerates the regression golden files.
//!
//! ```text
//! cargo run --example golden            # writes tests/regression/golden/*.json
//! cargo run --example golden -- DIR     # writes somewhere else
//! ```
//!
//! Run it only when a behaviour change is intended, then review the diff:
//! the whole point of golden files is that changes are visible.
//!
//! Author: Animesh Kumar Dubey

#[path = "../../internal/scenarios.rs"]
mod scenarios;

use std::path::PathBuf;

fn main() {
    let out = std::env::args()
        .nth(1)
        .map(PathBuf::from)
        .unwrap_or_else(|| {
            PathBuf::from(env!("CARGO_MANIFEST_DIR"))
                .join("tests")
                .join("regression")
                .join("golden")
        });
    std::fs::create_dir_all(&out).expect("create output directory");
    for (name, value) in scenarios::all() {
        let path = out.join(format!("{name}.json"));
        let text = serde_json::to_string_pretty(&value).expect("serialise") + "\n";
        std::fs::write(&path, text).expect("write golden file");
        println!("wrote {}", path.display());
    }
}
