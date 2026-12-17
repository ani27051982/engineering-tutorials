//! # Command
//!
//! Each edit is an object ([`AppendCommand`], [`DeleteCommand`]) that knows
//! how to `execute` itself on a receiver and how to `undo` itself. A
//! [`History`] keeps two stacks:
//!
//! * **undo stack**: commands that have run, newest on top.
//! * **redo stack**: commands that were undone, newest on top.
//!
//! Invariants (they match `designpatterns/fixtures/regression/command.json`):
//!
//! * A **new** command clears the redo stack: once you type after undoing,
//!   the undone future is gone (every editor behaves this way).
//! * Undo or redo with an empty stack is a no-op, not an error.
//!
//! [`History`] is generic over the receiver `R`, so the same undo/redo
//! machinery drives a [`TextEditor`] (`R = String`) here and an order state
//! machine in the integration tests.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// Why a command could not run. The receiver is left unchanged.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CommandError(pub String);

impl fmt::Display for CommandError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "command failed: {}", self.0)
    }
}

impl std::error::Error for CommandError {}

/// An undoable action on a receiver of type `R`.
pub trait Command<R> {
    /// Applies the action. On error the receiver must be left unchanged.
    ///
    /// # Errors
    /// [`CommandError`] if the action is not valid for the receiver's current state.
    fn execute(&mut self, receiver: &mut R) -> Result<(), CommandError>;

    /// Reverts exactly what the last successful `execute` did.
    fn undo(&mut self, receiver: &mut R);

    /// A short label for logs and debugging, e.g. `append("Hi")`.
    fn label(&self) -> String;
}

/// Undo/redo bookkeeping for one receiver.
pub struct History<R> {
    undo_stack: Vec<Box<dyn Command<R>>>,
    redo_stack: Vec<Box<dyn Command<R>>>,
}

impl<R> fmt::Debug for History<R> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let labels = |s: &Vec<Box<dyn Command<R>>>| s.iter().map(|c| c.label()).collect::<Vec<_>>();
        f.debug_struct("History")
            .field("undo", &labels(&self.undo_stack))
            .field("redo", &labels(&self.redo_stack))
            .finish()
    }
}

impl<R> Default for History<R> {
    fn default() -> Self {
        Self::new()
    }
}

impl<R> History<R> {
    /// Empty history.
    pub fn new() -> Self {
        History {
            undo_stack: Vec::new(),
            redo_stack: Vec::new(),
        }
    }

    /// Runs `command` and records it. A failed command is not recorded and
    /// does **not** clear the redo stack, because nothing happened.
    ///
    /// # Errors
    /// Whatever the command's `execute` returns.
    pub fn execute(
        &mut self,
        receiver: &mut R,
        mut command: Box<dyn Command<R>>,
    ) -> Result<(), CommandError> {
        command.execute(receiver)?;
        self.undo_stack.push(command);
        self.redo_stack.clear();
        Ok(())
    }

    /// Undoes the newest command. Returns `false` (no-op) if there is none.
    pub fn undo(&mut self, receiver: &mut R) -> bool {
        match self.undo_stack.pop() {
            Some(mut command) => {
                command.undo(receiver);
                self.redo_stack.push(command);
                true
            }
            None => false,
        }
    }

    /// Re-runs the newest undone command. Returns `Ok(false)` (no-op) if
    /// there is none.
    ///
    /// # Errors
    /// If re-executing fails (the receiver changed behind the history's back),
    /// the command stays on the redo stack and the error is returned.
    pub fn redo(&mut self, receiver: &mut R) -> Result<bool, CommandError> {
        let Some(mut command) = self.redo_stack.pop() else {
            return Ok(false);
        };
        if let Err(e) = command.execute(receiver) {
            self.redo_stack.push(command);
            return Err(e);
        }
        self.undo_stack.push(command);
        Ok(true)
    }

    /// Whether [`History::undo`] would do something.
    pub fn can_undo(&self) -> bool {
        !self.undo_stack.is_empty()
    }

    /// Whether [`History::redo`] would do something.
    pub fn can_redo(&self) -> bool {
        !self.redo_stack.is_empty()
    }
}

/// Appends text to the end of the document.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AppendCommand {
    text: String,
}

impl AppendCommand {
    /// A command that appends `text`.
    pub fn new(text: &str) -> Self {
        AppendCommand {
            text: text.to_string(),
        }
    }
}

impl Command<String> for AppendCommand {
    fn execute(&mut self, doc: &mut String) -> Result<(), CommandError> {
        doc.push_str(&self.text);
        Ok(())
    }

    fn undo(&mut self, doc: &mut String) {
        // Appending added exactly `self.text.len()` bytes at the end, so
        // truncating by that many bytes lands on a char boundary.
        doc.truncate(doc.len() - self.text.len());
    }

    fn label(&self) -> String {
        format!("append({:?})", self.text)
    }
}

/// Deletes the last `count` characters (fewer if the document is shorter).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DeleteCommand {
    count: usize,
    // Filled in by `execute`: undo needs to know *what* was deleted, not just how much.
    removed: String,
}

impl DeleteCommand {
    /// A command that deletes the last `count` characters.
    pub fn new(count: usize) -> Self {
        DeleteCommand {
            count,
            removed: String::new(),
        }
    }
}

impl Command<String> for DeleteCommand {
    fn execute(&mut self, doc: &mut String) -> Result<(), CommandError> {
        // Count *characters*, not bytes, so "é" counts as one and we never
        // split a multi-byte UTF-8 sequence.
        let keep_chars = doc.chars().count().saturating_sub(self.count);
        let cut = doc
            .char_indices()
            .nth(keep_chars)
            .map_or(doc.len(), |(i, _)| i);
        self.removed = doc.split_off(cut);
        Ok(())
    }

    fn undo(&mut self, doc: &mut String) {
        doc.push_str(&self.removed);
    }

    fn label(&self) -> String {
        format!("delete({})", self.count)
    }
}

/// A tiny text editor: a `String` plus a [`History`] of commands.
///
/// ```
/// use designpatterns::behavioral::command::TextEditor;
/// let mut editor = TextEditor::new();
/// editor.append("Hello");
/// editor.append(" World");
/// editor.undo();
/// assert_eq!(editor.text(), "Hello");
/// editor.redo();
/// assert_eq!(editor.text(), "Hello World");
/// ```
#[derive(Debug, Default)]
pub struct TextEditor {
    text: String,
    history: History<String>,
}

impl TextEditor {
    /// An empty document with no history.
    pub fn new() -> Self {
        Self::default()
    }

    /// The current document.
    pub fn text(&self) -> &str {
        &self.text
    }

    /// Runs any text command through the history.
    ///
    /// # Errors
    /// Whatever the command returns (the built-in ones never fail).
    pub fn run(&mut self, command: Box<dyn Command<String>>) -> Result<(), CommandError> {
        self.history.execute(&mut self.text, command)
    }

    /// Appends `text` (undoable).
    pub fn append(&mut self, text: &str) {
        // AppendCommand cannot fail, so ignoring the Ok(()) loses nothing.
        let _ = self.run(Box::new(AppendCommand::new(text)));
    }

    /// Deletes the last `count` characters (undoable).
    pub fn delete(&mut self, count: usize) {
        let _ = self.run(Box::new(DeleteCommand::new(count)));
    }

    /// Undoes the last edit; no-op on empty history. Returns whether anything changed.
    pub fn undo(&mut self) -> bool {
        self.history.undo(&mut self.text)
    }

    /// Redoes the last undone edit; no-op if there is none. Returns whether anything changed.
    pub fn redo(&mut self) -> bool {
        // Text commands never fail, so an Err cannot happen here.
        self.history.redo(&mut self.text).unwrap_or(false)
    }

    /// Whether there is something to undo.
    pub fn can_undo(&self) -> bool {
        self.history.can_undo()
    }

    /// Whether there is something to redo.
    pub fn can_redo(&self) -> bool {
        self.history.can_redo()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn append_then_undo_all_the_way() {
        let mut ed = TextEditor::new();
        ed.append("ab");
        ed.append("cd");
        assert!(ed.undo());
        assert!(ed.undo());
        assert_eq!(ed.text(), "");
        assert!(!ed.undo(), "undo on empty history is a no-op");
    }

    #[test]
    fn redo_restores_and_empty_redo_is_noop() {
        let mut ed = TextEditor::new();
        ed.append("ab");
        ed.undo();
        assert!(ed.redo());
        assert_eq!(ed.text(), "ab");
        assert!(!ed.redo());
    }

    #[test]
    fn new_command_clears_redo() {
        let mut ed = TextEditor::new();
        ed.append("x");
        ed.undo();
        assert!(ed.can_redo());
        ed.append("y");
        assert!(!ed.can_redo());
        assert_eq!(ed.text(), "y");
    }

    #[test]
    fn delete_more_than_length_clears_and_undo_restores() {
        let mut ed = TextEditor::new();
        ed.append("abc");
        ed.delete(2);
        assert_eq!(ed.text(), "a");
        ed.delete(10);
        assert_eq!(ed.text(), "");
        ed.undo();
        assert_eq!(ed.text(), "a");
        ed.undo();
        assert_eq!(ed.text(), "abc");
    }

    #[test]
    fn delete_counts_characters_not_bytes() {
        let mut ed = TextEditor::new();
        ed.append("café!");
        ed.delete(2);
        assert_eq!(ed.text(), "caf");
        ed.undo();
        assert_eq!(ed.text(), "café!");
    }

    #[test]
    fn failed_command_is_not_recorded() {
        struct Fails;
        impl Command<String> for Fails {
            fn execute(&mut self, _: &mut String) -> Result<(), CommandError> {
                Err(CommandError("nope".into()))
            }
            fn undo(&mut self, _: &mut String) {}
            fn label(&self) -> String {
                "fails".into()
            }
        }
        let mut ed = TextEditor::new();
        ed.append("a");
        ed.undo();
        assert_eq!(ed.run(Box::new(Fails)), Err(CommandError("nope".into())));
        assert!(ed.can_redo(), "a failed command must not clear redo");
        assert!(!ed.can_undo());
    }
}
