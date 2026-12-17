//! Runnable demo of the Memento lesson: the `Editor` saves opaque snapshots
//! of itself, and a bounded `History` keeps them for undo.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example behavioral_memento
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::behavioral::memento::{count_from, Editor, History, Snapshot};

/// Types, saves, edits and restores; shows the history's size limit, the
/// error for restoring another editor's snapshot, and an empty history.
fn main() {
    println!("== Memento (Editor + History) ==");

    let mut editor = Editor::new();
    let mut history: History<Snapshot> = match History::new(2) {
        Ok(h) => h,
        Err(e) => {
            println!("History::new(2) -> error: {e}");
            return;
        }
    };

    editor.type_text("Hello");
    history.push(editor.save());
    editor.type_text(" World");
    history.push(editor.save());
    editor.type_text("!!!");
    history.push(editor.save());
    // max_size 2: the oldest snapshot ("Hello") was dropped, not the newest.
    println!(
        "type Hello, World, !!! (saving each) -> {:?}, history size {}",
        editor.text(),
        history.size()
    );

    let _ = editor.move_to(5);
    editor.backspace(5);
    println!(
        "move_to(5), backspace(5) -> {:?} cursor {}",
        editor.text(),
        editor.cursor()
    );

    while let Ok(snapshot) = history.pop() {
        match editor.restore(&snapshot) {
            Ok(()) => println!(
                "restore(pop()) -> {:?} cursor {}",
                editor.text(),
                editor.cursor()
            ),
            Err(e) => println!("restore -> error: {e}"),
        }
    }

    // Edge case: popping an empty history is an error, not a panic.
    match history.pop() {
        Ok(_) => println!("pop() on empty -> unexpected snapshot"),
        Err(e) => println!("pop() on empty -> error: {e}"),
    }

    // Error paths. A snapshot is tied to the editor that made it.
    let other = Editor::new();
    match editor.restore(&other.save()) {
        Ok(()) => println!("restore(other editor's snapshot) -> unexpected ok"),
        Err(e) => println!("restore(other editor's snapshot) -> error: {e}"),
    }
    match editor.move_to(999) {
        Ok(()) => println!("move_to(999) -> unexpected ok"),
        Err(e) => println!("move_to(999) -> error: {e}"),
    }
    println!(
        "count_from(-1) -> {:?}",
        count_from(-1).map_err(|e| e.to_string())
    );
    match History::<Snapshot>::new(0) {
        Ok(_) => println!("History::new(0) -> unexpected ok"),
        Err(e) => println!("History::new(0) -> error: {e}"),
    }
}
