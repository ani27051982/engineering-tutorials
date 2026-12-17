//! # String builder
//!
//! A mutable character buffer with an explicit capacity, the idea behind
//! Java's `StringBuilder`, C#'s `StringBuilder` and Rust's own `String`
//! (which is a `Vec<u8>` underneath). Text is added in place; when
//! `len + k` characters would not fit, the capacity **doubles** (as often as
//! needed) before the copy. Doubling is what makes a long series of appends
//! O(1) amortised per character instead of O(n) each.
//!
//! Rules shared with the other languages: capacity starts at 16, grows by
//! doubling until the new text fits, is checked by `insert` as well as by
//! `append`, and never shrinks (`clear` keeps it).
//!
//! The buffer is a `Vec<char>`, so `char_at` is O(1) for any character; a
//! real Rust program would use `String` (UTF-8 bytes) and accept that
//! "the i-th character" is O(i) there.
//!
//! | Operation | Time |
//! |---|---|
//! | `append(s)` | O(k) amortised, k = characters added |
//! | `insert(i, s)`, `delete(start, end)` | O(n) (shifts the tail) |
//! | `char_at`, `len`, `capacity` | O(1) |
//! | `reverse`, `to_string` | O(n) |
//!
//! Author: Animesh Kumar Dubey

use crate::DsaError;
use std::fmt;

/// Capacity of a new builder, in characters.
pub const INITIAL_CAPACITY: usize = 16;

/// A growable character buffer with an explicit doubling capacity.
///
/// Invariant: `chars.len() <= capacity`, and `capacity` is
/// `16 · 2^k` for some `k ≥ 0`.
///
/// ```
/// use dsa::datastructures::string::builder::StringBuilder;
///
/// let mut sb = StringBuilder::new();
/// sb.append("world");
/// sb.insert(0, "hello ").unwrap();
/// assert_eq!(sb.to_string(), "hello world");
/// sb.append(", again!"); // 19 characters: capacity 16 -> 32
/// assert_eq!(sb.capacity(), 32);
/// sb.delete(5, 11).unwrap();
/// assert_eq!(sb.to_string(), "hello, again!");
/// assert_eq!(sb.char_at(1), Ok('e'));
/// ```
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StringBuilder {
    chars: Vec<char>,
    capacity: usize,
}

impl Default for StringBuilder {
    fn default() -> Self {
        Self::new()
    }
}

impl StringBuilder {
    /// An empty builder with capacity [`INITIAL_CAPACITY`]. O(1).
    pub fn new() -> Self {
        Self {
            chars: Vec::with_capacity(INITIAL_CAPACITY),
            capacity: INITIAL_CAPACITY,
        }
    }

    /// Number of characters. O(1). (Called `length` in the fixtures.)
    pub fn len(&self) -> usize {
        self.chars.len()
    }

    /// `true` when the buffer holds no characters. O(1).
    pub fn is_empty(&self) -> bool {
        self.chars.is_empty()
    }

    /// Current capacity in characters. O(1).
    pub fn capacity(&self) -> usize {
        self.capacity
    }

    /// Appends `s` at the end. O(k) amortised.
    pub fn append(&mut self, s: &str) {
        self.reserve(s.chars().count());
        self.chars.extend(s.chars());
    }

    /// Inserts `s` before position `index`; `index == len` appends. O(n).
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `index <= len`.
    pub fn insert(&mut self, index: usize, s: &str) -> Result<(), DsaError> {
        if index > self.len() {
            return Err(DsaError::IndexOutOfBounds {
                index,
                len: self.len(),
            });
        }
        // Growth is checked here too, not only in `append`.
        self.reserve(s.chars().count());
        self.chars.splice(index..index, s.chars());
        Ok(())
    }

    /// Removes the characters in `start..end` (half-open). O(n).
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `start <= end <= len`.
    pub fn delete(&mut self, start: usize, end: usize) -> Result<(), DsaError> {
        if end > self.len() {
            return Err(DsaError::IndexOutOfBounds {
                index: end,
                len: self.len(),
            });
        }
        if start > end {
            return Err(DsaError::IndexOutOfBounds {
                index: start,
                len: end,
            });
        }
        self.chars.drain(start..end);
        Ok(())
    }

    /// The character at `index`. O(1).
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `index < len`.
    pub fn char_at(&self, index: usize) -> Result<char, DsaError> {
        self.chars
            .get(index)
            .copied()
            .ok_or(DsaError::IndexOutOfBounds {
                index,
                len: self.len(),
            })
    }

    /// Reverses the characters in place. O(n).
    pub fn reverse(&mut self) {
        self.chars.reverse();
    }

    /// Removes every character; the capacity is kept. O(1) for `char`s.
    pub fn clear(&mut self) {
        self.chars.clear();
    }

    /// Doubles `capacity` until `len + extra` characters fit.
    fn reserve(&mut self, extra: usize) {
        while self.len() + extra > self.capacity {
            self.capacity *= 2;
        }
        // Keep the real buffer in step, so the doubling is not just a number.
        self.chars.reserve(self.capacity - self.len());
    }
}

impl fmt::Display for StringBuilder {
    /// Writes the buffered text, so `to_string()` (from [`ToString`]) gives
    /// the contents. O(n).
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        self.chars
            .iter()
            .try_for_each(|&c| fmt::Write::write_char(f, c))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_builder() {
        let mut sb = StringBuilder::new();
        assert_eq!((sb.len(), sb.capacity()), (0, 16));
        assert_eq!(sb.to_string(), "");
        assert!(sb.char_at(0).is_err());
        assert_eq!(sb.delete(0, 0), Ok(()));
        assert!(sb.delete(0, 1).is_err());
        assert!(sb.insert(1, "x").is_err());
        sb.reverse();
        assert!(sb.is_empty());
    }

    #[test]
    fn insert_triggers_growth() {
        let mut sb = StringBuilder::new();
        sb.append(&"a".repeat(16));
        assert_eq!(sb.capacity(), 16);
        sb.insert(8, "b").unwrap();
        assert_eq!(sb.capacity(), 32);
        sb.insert(0, &"c".repeat(40)).unwrap();
        assert_eq!((sb.len(), sb.capacity()), (57, 64));
    }

    #[test]
    fn delete_and_reverse_and_clear() {
        let mut sb = StringBuilder::new();
        sb.append("abcdef");
        assert!(sb.delete(4, 2).is_err());
        sb.delete(1, 3).unwrap();
        assert_eq!(sb.to_string(), "adef");
        sb.reverse();
        assert_eq!(sb.to_string(), "feda");
        assert_eq!(sb.char_at(3), Ok('a'));
        sb.append(&"x".repeat(30));
        sb.clear();
        assert_eq!((sb.len(), sb.capacity()), (0, 64));
    }
}
