//! Runnable demo of the Composite lesson: files and directories share the
//! `Node` trait, so a whole tree answers `size()` like a single file does.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example structural_composite
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::structural::composite::{Directory, File, FsError, Node};

/// Builds a small tree, asks it for size, file count, a listing and a search,
/// then shows the errors the tree refuses (file child, cycle, duplicate).
fn main() {
    println!("== Composite (file system) ==");
    if let Err(e) = run() {
        println!("unexpected error: {e}");
    }
}

fn run() -> Result<(), FsError> {
    let root = Directory::new("root")?;
    let docs = Directory::new("docs")?;
    docs.add(File::new("a.txt", 40)?)?;
    docs.add(File::new("b.md", 15)?)?;
    root.add(docs.clone())?;
    let readme = File::new("c.txt", 5)?;
    root.add(readme.clone())?;
    println!("build root/{{docs/{{a.txt 40, b.md 15}}, c.txt 5}}");

    // One call on the root recurses through every child.
    println!("root.size() -> {}", root.size());
    println!("root.file_count() -> {}", root.file_count());
    println!(
        "docs.size() -> {} (a directory is just another node)",
        docs.size()
    );
    println!(
        "root.find_by_extension(\"txt\") -> {:?}",
        root.find_by_extension("txt")
    );
    for line in root.listing() {
        println!("  listing: {line}");
    }

    // Edge case: an empty directory has size 0.
    let empty = Directory::new("empty")?;
    println!("Directory(\"empty\").size() -> {}", empty.size());

    // Error paths: the tree keeps its invariants.
    let show = |label: &str, r: Result<(), FsError>| match r {
        Ok(()) => println!("{label} -> ok"),
        Err(e) => println!("{label} -> error: {e}"),
    };
    show("c.txt.add(empty)", readme.add(empty.clone()));
    show("docs.add(root)", docs.add(root.clone()));
    show(
        "root.add(File(\"c.txt\"))",
        root.add(File::new("c.txt", 1)?),
    );
    show("empty.add(docs)", empty.add(docs.clone()));
    match File::new("", 1) {
        Ok(_) => println!("File::new(\"\") -> unexpected ok"),
        Err(e) => println!("File::new(\"\", 1) -> error: {e}"),
    }
    Ok(())
}
