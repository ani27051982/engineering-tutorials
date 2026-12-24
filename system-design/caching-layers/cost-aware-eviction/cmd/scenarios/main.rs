//! Runs every worked example and prints its result (the same JSON the
//! golden files hold). `make run-all` runs it before its server check.
//!
//! ```text
//! cargo run --example scenarios            # every example
//! cargo run --example scenarios -- flash   # those with "flash" in the name
//! ```
//!
//! Author: Animesh Kumar Dubey

#[path = "../../internal/scenarios.rs"]
mod scenarios;

fn main() {
    let filter = std::env::args().nth(1).unwrap_or_default();
    let mut chosen = scenarios::all();
    chosen.retain(|(name, _)| name.contains(&filter));
    if chosen.is_empty() {
        eprintln!("no example matches {filter:?}");
        std::process::exit(1);
    }
    for (name, value) in &chosen {
        let text = serde_json::to_string_pretty(value).expect("serialise");
        println!("== {name}\n{text}");
    }
    println!("ran {} examples", chosen.len());
}
