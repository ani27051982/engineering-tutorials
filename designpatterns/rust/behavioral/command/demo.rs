//! Runnable demo of the Command lesson: edits are command objects kept in a
//! `History`, so they can be undone and redone.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example behavioral_command
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::behavioral::command::{
    AppendCommand, Command, CommandError, DeleteCommand, History, TextEditor,
};

/// A command written outside the lesson: upper-cases the whole text and
/// remembers the old text so it can undo itself.
struct UpperCase {
    before: String,
}

impl Command<String> for UpperCase {
    fn execute(&mut self, receiver: &mut String) -> Result<(), CommandError> {
        self.before = receiver.clone();
        *receiver = receiver.to_uppercase();
        Ok(())
    }

    fn undo(&mut self, receiver: &mut String) {
        *receiver = std::mem::take(&mut self.before);
    }

    fn label(&self) -> String {
        "upper".to_string()
    }
}

/// Runs append, delete, undo and redo on a `TextEditor`, adds a custom
/// command, and shows the edge cases of an empty history.
fn main() {
    println!("== Command (TextEditor) ==");

    let mut ed = TextEditor::new();
    ed.append("Hello");
    ed.append(" World");
    println!("append Hello, append \" World\" -> {:?}", ed.text());
    println!("undo() -> {} -> {:?}", ed.undo(), ed.text());
    println!("redo() -> {} -> {:?}", ed.redo(), ed.text());
    ed.delete(6);
    println!("delete(6) -> {:?}", ed.text());
    println!("undo() -> {} -> {:?}", ed.undo(), ed.text());

    // A new command after an undo clears the redo stack (the usual editor rule).
    ed.undo();
    ed.append("!");
    println!(
        "undo, append \"!\" -> {:?}, can_redo() -> {}",
        ed.text(),
        ed.can_redo()
    );

    match ed.run(Box::new(UpperCase {
        before: String::new(),
    })) {
        Ok(()) => println!("run(UpperCase) -> {:?}", ed.text()),
        Err(e) => println!("run(UpperCase) -> error: {e}"),
    }
    println!("undo() -> {} -> {:?}", ed.undo(), ed.text());

    // The History can drive any receiver, not just the built-in editor.
    let mut text = String::from("abc");
    let mut history: History<String> = History::new();
    let _ = history.execute(&mut text, Box::new(AppendCommand::new("def")));
    let _ = history.execute(&mut text, Box::new(DeleteCommand::new(2)));
    println!("History on \"abc\": append def, delete 2 -> {text:?}");
    history.undo(&mut text);
    println!("history.undo() -> {text:?}");

    // Edge case: undo / redo with nothing to undo or redo just return false.
    let mut fresh = TextEditor::new();
    println!(
        "fresh editor: undo() -> {}, redo() -> {}, can_undo() -> {}",
        fresh.undo(),
        fresh.redo(),
        fresh.can_undo()
    );
}
