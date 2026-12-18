//! Runs every worked example and prints its result (the same JSON the
//! golden files hold). `make run-all` runs this before its server smoke
//! check, so a broken example fails CI.
//!
//! ```text
//! cargo run --example scenarios             # every example
//! cargo run --example scenarios -- routing    # only the ones whose name contains "routing"
//! ```
//!
//! Author: Animesh Kumar Dubey

#[path = "../../internal/scenarios.rs"]
mod scenarios;

fn main() {
    let filter = std::env::args().nth(1).unwrap_or_default();
    let mut ran = 0;
    for (name, value) in scenarios::all() {
        if !name.contains(filter.as_str()) {
            continue;
        }
        println!("== {name}");
        println!(
            "{}",
            serde_json::to_string_pretty(&value).expect("serialise")
        );
        ran += 1;
    }
    if ran == 0 {
        eprintln!("no example matches {filter:?}");
        std::process::exit(1);
    }
    println!("ran {ran} examples");
}
