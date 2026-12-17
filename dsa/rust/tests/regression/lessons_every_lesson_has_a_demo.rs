//! Guards the runnable demos: every lesson folder must have a `demo.rs`
//! with a `fn main`, registered in `Cargo.toml` as an `[[example]]` under
//! the agreed name, so `cargo run --example <name>` and `make run-all` reach
//! it. A new lesson without a demo, or a demo nobody registered, fails here.
//!
//! Lesson folders are `datastructures/<topic>/` (example name `<topic>`) and
//! `algorithms/<category>/<algorithm>/` (example name
//! `<category>_<algorithm>`); `algorithms/graphutil/` is support code, not a
//! lesson. The demos themselves are compiled by `cargo build --examples`
//! (and `make lint`) and run by `make run-all`; this test only checks that
//! none is missing.
//!
//! Author: Animesh Kumar Dubey

use std::fs;
use std::path::{Path, PathBuf};

/// The folder that holds `Cargo.toml`.
fn crate_root() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
}

/// Names of the sub-folders of `dir`, sorted.
fn sub_folders(dir: &Path) -> Vec<String> {
    let mut names: Vec<String> = fs::read_dir(dir)
        .unwrap_or_else(|e| panic!("cannot list {}: {e}", dir.display()))
        .filter_map(|entry| {
            let path = entry.ok()?.path();
            path.is_dir()
                .then(|| path.file_name()?.to_str().map(str::to_owned))
                .flatten()
        })
        .collect();
    names.sort();
    names
}

/// Every lesson as `(example name, demo path relative to the crate root)`.
fn lessons() -> Vec<(String, String)> {
    let root = crate_root();
    let mut out = Vec::new();
    for topic in sub_folders(&root.join("datastructures")) {
        out.push((topic.clone(), format!("datastructures/{topic}/demo.rs")));
    }
    for category in sub_folders(&root.join("algorithms")) {
        if category == "graphutil" {
            continue; // support code for the graph lessons, not a lesson
        }
        for algorithm in sub_folders(&root.join("algorithms").join(&category)) {
            out.push((
                format!("{category}_{algorithm}"),
                format!("algorithms/{category}/{algorithm}/demo.rs"),
            ));
        }
    }
    out
}

/// The `(name, path)` pair of every `[[example]]` table in `Cargo.toml`.
/// A tiny reader is enough: each table is `[[example]]`, then `name = "..."`
/// and `path = "..."` lines.
fn registered_examples() -> Vec<(String, String)> {
    let manifest = fs::read_to_string(crate_root().join("Cargo.toml")).expect("Cargo.toml exists");
    let value = |line: &str, key: &str| {
        let rest = line
            .trim()
            .strip_prefix(key)?
            .trim_start()
            .strip_prefix('=')?;
        Some(rest.trim().trim_matches('"').to_owned())
    };
    let mut out = Vec::new();
    let mut lines = manifest.lines();
    while let Some(line) = lines.next() {
        if line.trim() != "[[example]]" {
            continue;
        }
        let (mut name, mut path) = (None, None);
        for field in lines.by_ref().take_while(|l| !l.trim().is_empty()) {
            name = name.or_else(|| value(field, "name"));
            path = path.or_else(|| value(field, "path"));
        }
        out.push((
            name.expect("every [[example]] has a name"),
            path.expect("every [[example]] has a path"),
        ));
    }
    out
}

#[test]
fn every_lesson_folder_has_a_demo_with_main() {
    let missing: Vec<String> = lessons()
        .into_iter()
        .filter(|(_, path)| {
            fs::read_to_string(crate_root().join(path))
                .map_or(true, |source| !source.contains("fn main()"))
        })
        .map(|(_, path)| path)
        .collect();
    assert!(
        missing.is_empty(),
        "lesson folders without a demo.rs containing `fn main()`: {missing:?}"
    );
}

#[test]
fn every_demo_is_registered_as_an_example_under_its_lesson_name() {
    let lessons = lessons();
    let examples = registered_examples();
    let unregistered: Vec<&(String, String)> = lessons
        .iter()
        .filter(|lesson| !examples.contains(lesson))
        .collect();
    assert!(
        unregistered.is_empty(),
        "add an [[example]] to Cargo.toml for each of these (name, path): {unregistered:?}"
    );
    // One demo per lesson folder, and no example pointing anywhere else.
    assert_eq!(
        examples.len(),
        lessons.len(),
        "Cargo.toml has {} examples for {} lesson folders",
        examples.len(),
        lessons.len()
    );
}

#[test]
fn demos_are_examples_not_library_modules() {
    // A `mod demo;` in a lesson would compile the demo into the library,
    // where `fn main` is dead code; examples are separate crates instead.
    let declared: Vec<String> = lessons()
        .into_iter()
        .filter_map(|(_, path)| {
            let module = path.replace("demo.rs", "mod.rs");
            let source = fs::read_to_string(crate_root().join(&module)).ok()?;
            source.contains("mod demo").then_some(module)
        })
        .collect();
    assert!(declared.is_empty(), "remove `mod demo` from: {declared:?}");
}
