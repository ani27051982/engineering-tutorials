//! # Memento
//!
//! Save and restore an editor's state without exposing it.
//!
//! * [`Editor`] is the originator: it creates snapshots of itself and is the
//!   only code that reads them back.
//! * [`Snapshot`] is the memento. Its fields are private to this module, it
//!   has no getters, and its `Debug` output hides the contents, so code
//!   outside this module (including any caretaker) cannot read or change it.
//! * [`History<S>`](History) is the caretaker: a bounded undo stack. It is
//!   generic over the snapshot type with no trait bound, so even inside this
//!   module it cannot depend on what a snapshot holds; it only pushes and pops.
//!
//! Positions count characters (`char`s), not bytes, so `"é"` is one position.
//!
//! Behaviour matches `designpatterns/fixtures/regression/memento.json`.
//!
//! ```
//! use designpatterns::behavioral::memento::{Editor, History, Snapshot};
//! let mut editor = Editor::new();
//! let mut history: History<Snapshot> = History::new(10).unwrap();
//! editor.type_text("Hello");
//! history.push(editor.save());
//! editor.type_text(" World");
//! editor.restore(&history.pop().unwrap()).unwrap();
//! assert_eq!(editor.text(), "Hello");
//! ```
//!
//! Author: Animesh Kumar Dubey

use std::collections::VecDeque;
use std::fmt;
use std::sync::atomic::{AtomicU64, Ordering};

/// Why an editor or history operation was refused. Nothing changed.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum MementoError {
    /// `move_to` outside `0..=len`: `(position, len)`.
    InvalidPosition(usize, usize),
    /// A negative count. [`Editor::backspace`] takes a `usize`, so this comes
    /// from code that converts a signed count (input, JSON), see [`count_from`].
    NegativeCount(i64),
    /// `restore` was given a snapshot taken from a different editor.
    ForeignSnapshot,
    /// `pop` with nothing saved: restoring with nothing saved is an error.
    EmptyHistory,
    /// [`History::new`] with a size below 1.
    InvalidMaxSize(usize),
}

impl fmt::Display for MementoError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            MementoError::InvalidPosition(p, n) => write!(f, "position {p} is outside 0..{n}"),
            MementoError::NegativeCount(c) => write!(f, "count must not be negative: {c}"),
            MementoError::ForeignSnapshot => write!(f, "snapshot belongs to a different editor"),
            MementoError::EmptyHistory => write!(f, "nothing to restore: the history is empty"),
            MementoError::InvalidMaxSize(m) => write!(f, "history size must be at least 1: {m}"),
        }
    }
}

impl std::error::Error for MementoError {}

/// Converts a signed count into a `usize` for [`Editor::backspace`].
///
/// # Errors
/// [`MementoError::NegativeCount`] below zero.
pub fn count_from(count: i64) -> Result<usize, MementoError> {
    usize::try_from(count).map_err(|_| MementoError::NegativeCount(count))
}

// Each editor gets a unique id so a snapshot can name its owner without a
// borrow (a `&Editor` inside the snapshot would freeze the editor).
static NEXT_EDITOR_ID: AtomicU64 = AtomicU64::new(1);

/// An opaque record of an editor's text and cursor.
///
/// It owns a copy of the text, so later edits never change it. There is
/// deliberately no way to read or change what it holds outside this module.
#[derive(Clone, PartialEq, Eq)]
pub struct Snapshot {
    owner: u64,
    text: String,
    cursor: usize,
}

impl fmt::Debug for Snapshot {
    /// Says what it is without revealing the contents.
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("Snapshot")
    }
}

/// The originator: a text buffer with a cursor.
#[derive(Debug)]
pub struct Editor {
    id: u64,
    text: String,
    cursor: usize, // in chars
}

impl Default for Editor {
    fn default() -> Self {
        Self::new()
    }
}

impl Editor {
    /// An empty editor with the cursor at 0.
    pub fn new() -> Self {
        Editor {
            id: NEXT_EDITOR_ID.fetch_add(1, Ordering::Relaxed),
            text: String::new(),
            cursor: 0,
        }
    }

    /// The current text.
    pub fn text(&self) -> &str {
        &self.text
    }

    /// The cursor position in characters (0 = before the first).
    pub fn cursor(&self) -> usize {
        self.cursor
    }

    fn len(&self) -> usize {
        self.text.chars().count()
    }

    // Byte offset of character position `pos` (pos may equal the length).
    fn byte_at(&self, pos: usize) -> usize {
        self.text
            .char_indices()
            .nth(pos)
            .map_or(self.text.len(), |(i, _)| i)
    }

    /// Inserts `s` at the cursor and moves the cursor past it.
    /// (`type` is a Rust keyword, hence the name.)
    pub fn type_text(&mut self, s: &str) {
        let at = self.byte_at(self.cursor);
        self.text.insert_str(at, s);
        self.cursor += s.chars().count();
    }

    /// Puts the cursor at `position`.
    ///
    /// # Errors
    /// [`MementoError::InvalidPosition`] unless `position <= len(text)`;
    /// the editor is unchanged then.
    pub fn move_to(&mut self, position: usize) -> Result<(), MementoError> {
        let n = self.len();
        if position > n {
            return Err(MementoError::InvalidPosition(position, n));
        }
        self.cursor = position;
        Ok(())
    }

    /// Deletes up to `count` characters before the cursor (fewer near the
    /// start) and moves the cursor back.
    pub fn backspace(&mut self, count: usize) {
        let start = self.cursor.saturating_sub(count);
        let (from, to) = (self.byte_at(start), self.byte_at(self.cursor));
        self.text.replace_range(from..to, "");
        self.cursor = start;
    }

    /// Captures text and cursor.
    pub fn save(&self) -> Snapshot {
        Snapshot {
            owner: self.id,
            text: self.text.clone(),
            cursor: self.cursor,
        }
    }

    /// Puts text and cursor back exactly as they were when `snapshot` was taken.
    ///
    /// # Errors
    /// [`MementoError::ForeignSnapshot`] if it was taken from another editor.
    pub fn restore(&mut self, snapshot: &Snapshot) -> Result<(), MementoError> {
        if snapshot.owner != self.id {
            return Err(MementoError::ForeignSnapshot);
        }
        self.text.clone_from(&snapshot.text);
        self.cursor = snapshot.cursor;
        Ok(())
    }
}

/// The caretaker: a bounded LIFO stack of snapshots of any type `S`.
#[derive(Debug, Clone)]
pub struct History<S> {
    stack: VecDeque<S>,
    max_size: usize,
}

impl<S> History<S> {
    /// Keeps at most `max_size` snapshots.
    ///
    /// # Errors
    /// [`MementoError::InvalidMaxSize`] if `max_size` is 0.
    pub fn new(max_size: usize) -> Result<Self, MementoError> {
        if max_size < 1 {
            return Err(MementoError::InvalidMaxSize(max_size));
        }
        Ok(History {
            // Grows as needed: reserving `max_size` slots up front would panic
            // or take gigabytes for a large limit.
            stack: VecDeque::new(),
            max_size,
        })
    }

    /// Stores `snapshot`; when full, the *oldest* one is dropped, never the newest.
    pub fn push(&mut self, snapshot: S) {
        if self.stack.len() == self.max_size {
            self.stack.pop_front();
        }
        self.stack.push_back(snapshot);
    }

    /// Removes and returns the newest snapshot.
    ///
    /// # Errors
    /// [`MementoError::EmptyHistory`] if nothing is saved.
    pub fn pop(&mut self) -> Result<S, MementoError> {
        self.stack.pop_back().ok_or(MementoError::EmptyHistory)
    }

    /// How many snapshots are stored.
    pub fn size(&self) -> usize {
        self.stack.len()
    }

    /// Whether nothing is stored.
    pub fn is_empty(&self) -> bool {
        self.stack.is_empty()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn typing_inserts_at_the_cursor() {
        let mut e = Editor::new();
        e.type_text("held");
        e.move_to(2).unwrap();
        e.type_text("LLO WOR");
        assert_eq!(e.text(), "heLLO WORld");
        assert_eq!(e.cursor(), 9);
    }

    #[test]
    fn move_to_out_of_range_is_an_error_and_changes_nothing() {
        let mut e = Editor::new();
        e.type_text("abc");
        assert_eq!(e.move_to(4), Err(MementoError::InvalidPosition(4, 3)));
        assert_eq!(e.cursor(), 3);
        e.move_to(0).unwrap();
        e.move_to(3).unwrap();
    }

    #[test]
    fn backspace_stops_at_the_start() {
        let mut e = Editor::new();
        e.type_text("hello");
        e.move_to(3).unwrap();
        e.backspace(2);
        assert_eq!((e.text(), e.cursor()), ("hlo", 1));
        e.backspace(50);
        assert_eq!((e.text(), e.cursor()), ("lo", 0));
        e.backspace(0);
        assert_eq!(e.text(), "lo");
    }

    #[test]
    fn positions_count_characters_not_bytes() {
        let mut e = Editor::new();
        e.type_text("café");
        assert_eq!(e.cursor(), 4);
        e.backspace(1);
        assert_eq!(e.text(), "caf");
        e.move_to(1).unwrap();
        e.type_text("ñ");
        assert_eq!((e.text(), e.cursor()), ("cñaf", 2));
    }

    #[test]
    fn count_from_rejects_negative_counts() {
        assert_eq!(count_from(3), Ok(3));
        assert_eq!(count_from(-1), Err(MementoError::NegativeCount(-1)));
    }

    #[test]
    fn restore_brings_back_text_and_cursor() {
        let mut e = Editor::new();
        e.type_text("draft");
        e.move_to(2).unwrap();
        let snap = e.save();
        e.type_text("XYZ");
        e.move_to(0).unwrap();
        e.restore(&snap).unwrap();
        assert_eq!((e.text(), e.cursor()), ("draft", 2));
        // A snapshot can be restored more than once.
        e.backspace(2);
        e.restore(&snap).unwrap();
        assert_eq!(e.text(), "draft");
    }

    #[test]
    fn a_snapshot_from_another_editor_is_rejected() {
        let mut a = Editor::new();
        let mut b = Editor::new();
        b.type_text("other");
        a.type_text("mine");
        assert_eq!(a.restore(&b.save()), Err(MementoError::ForeignSnapshot));
        assert_eq!(a.text(), "mine");
    }

    #[test]
    fn snapshot_debug_hides_its_contents() {
        let mut e = Editor::new();
        e.type_text("secret");
        assert_eq!(format!("{:?}", e.save()), "Snapshot");
    }

    #[test]
    fn history_is_lifo_and_bounded() {
        assert_eq!(
            History::<u8>::new(0).unwrap_err(),
            MementoError::InvalidMaxSize(0)
        );
        let mut h = History::new(2).unwrap();
        assert!(h.is_empty());
        h.push(1);
        h.push(2);
        h.push(3); // drops 1, the oldest
        assert_eq!(h.size(), 2);
        assert_eq!(h.pop(), Ok(3));
        assert_eq!(h.pop(), Ok(2));
        assert_eq!(h.pop(), Err(MementoError::EmptyHistory));
        assert!(h.is_empty());
    }

    #[test]
    fn a_huge_limit_reserves_no_memory_up_front() {
        let mut h = History::new(usize::MAX).unwrap();
        h.push("a");
        assert_eq!(h.pop(), Ok("a"));
    }

    #[test]
    fn history_of_size_one_keeps_only_the_newest() {
        let mut h = History::new(1).unwrap();
        h.push("a");
        h.push("b");
        assert_eq!(h.size(), 1);
        assert_eq!(h.pop(), Ok("b"));
    }

    #[test]
    fn error_messages() {
        assert_eq!(
            MementoError::EmptyHistory.to_string(),
            "nothing to restore: the history is empty"
        );
        assert_eq!(
            MementoError::InvalidPosition(9, 3).to_string(),
            "position 9 is outside 0..3"
        );
    }
}
