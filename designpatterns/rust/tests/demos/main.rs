//! Demo suite: runs every `[[example]]` in `Cargo.toml` (the runnable demo
//! next to each lesson) and compares what it prints with
//! `tests/demos/golden/<name>.txt`, so a demo that panics or starts printing
//! something different fails the tests. After an intended change, refresh
//! the golden files with
//!
//! ```text
//! UPDATE_GOLDEN=1 cargo test --test demos
//! ```
//!
//! Run with `make test-demos` or `cargo test --test demos`.
//!
//! Author: Animesh Kumar Dubey

use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;

const MANIFEST_DIR: &str = env!("CARGO_MANIFEST_DIR");

/// The `name = "..."` of every `[[example]]` table in Cargo.toml.
fn example_names() -> Vec<String> {
    let manifest =
        fs::read_to_string(Path::new(MANIFEST_DIR).join("Cargo.toml")).expect("Cargo.toml");
    let mut names = Vec::new();
    let mut in_example = false;
    for line in manifest.lines().map(str::trim) {
        if line.starts_with('[') {
            in_example = line == "[[example]]";
        } else if in_example {
            if let Some(rest) = line.strip_prefix("name") {
                let value = rest
                    .trim_start()
                    .trim_start_matches('=')
                    .trim()
                    .trim_matches('"');
                names.push(value.to_string());
            }
        }
    }
    names
}

/// `target/<profile>/examples`, next to the `deps` folder this test runs from.
/// `cargo test` builds the examples before it runs any test; when only this
/// suite was built, the examples are built here first.
fn examples_dir(names: &[String]) -> PathBuf {
    let exe = std::env::current_exe().expect("test binary path");
    let profile_dir = exe
        .parent()
        .and_then(Path::parent)
        .expect("target/<profile>");
    let dir = profile_dir.join("examples");
    if names.iter().any(|n| !dir.join(binary(n)).exists()) {
        let mut build = Command::new(std::env::var("CARGO").unwrap_or_else(|_| "cargo".into()));
        build
            .args(["build", "--quiet", "--examples", "--manifest-path"])
            .arg(Path::new(MANIFEST_DIR).join("Cargo.toml"))
            .arg("--target-dir")
            .arg(profile_dir.parent().expect("target dir"));
        if profile_dir.file_name().is_some_and(|p| p == "release") {
            build.arg("--release");
        }
        assert!(
            build.status().expect("run cargo").success(),
            "cargo build --examples failed"
        );
    }
    dir
}

fn binary(name: &str) -> String {
    format!("{name}{}", std::env::consts::EXE_SUFFIX)
}

/// The first line that differs, for a readable failure.
fn first_difference(want: &str, got: &str) -> String {
    let (w, g): (Vec<_>, Vec<_>) = (want.lines().collect(), got.lines().collect());
    for i in 0..w.len().max(g.len()) {
        let (a, b) = (
            w.get(i).copied().unwrap_or("<end>"),
            g.get(i).copied().unwrap_or("<end>"),
        );
        if a != b {
            return format!("line {}:\n  want: {a}\n  got:  {b}", i + 1);
        }
    }
    "same lines, different line endings".to_string()
}

#[test]
fn every_demo_prints_its_golden_output() {
    let names = example_names();
    assert!(!names.is_empty(), "no [[example]] in Cargo.toml");
    let dir = examples_dir(&names);
    let golden = Path::new(MANIFEST_DIR)
        .join("tests")
        .join("demos")
        .join("golden");
    let update = std::env::var_os("UPDATE_GOLDEN").is_some();
    let mut failures = Vec::new();
    for name in &names {
        let out = Command::new(dir.join(binary(name)))
            .current_dir(MANIFEST_DIR)
            .output()
            .unwrap_or_else(|e| panic!("run example {name}: {e}"));
        let got = String::from_utf8_lossy(&out.stdout).into_owned();
        if !out.status.success() {
            failures.push(format!(
                "{name}: exited with {}\n{}",
                out.status,
                String::from_utf8_lossy(&out.stderr)
            ));
            continue;
        }
        let path = golden.join(format!("{name}.txt"));
        if update {
            fs::create_dir_all(&golden).expect("create golden dir");
            fs::write(&path, &got).expect("write golden file");
            continue;
        }
        match fs::read_to_string(&path) {
            Ok(want) if want == got => {}
            Ok(want) => failures.push(format!(
                "{name}: output differs from {}, {}",
                path.display(),
                first_difference(&want, &got)
            )),
            Err(e) => failures.push(format!(
                "{name}: cannot read {}: {e} (UPDATE_GOLDEN=1 writes it)",
                path.display()
            )),
        }
    }
    assert!(
        failures.is_empty(),
        "{} of {} demos failed:\n{}",
        failures.len(),
        names.len(),
        failures.join("\n")
    );
}
