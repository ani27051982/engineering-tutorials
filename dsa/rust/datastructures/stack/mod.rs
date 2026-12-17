//! # Stack (last in, first out)
//!
//! A stack only lets you touch the most recently added element. That one
//! restriction is what makes it the right tool for undo history, matching
//! brackets, depth-first search and the call stack itself.
//!
//! Backed by a `Vec<T>`: the end of the `Vec` is the top of the stack, so
//! `push` and `pop` never shift other elements.
//!
//! | Operation | Time |
//! |---|---|
//! | `push` | O(1) amortised |
//! | `pop`, `peek`, `len`, `is_empty` | O(1) |
//!
//! Author: Animesh Kumar Dubey

use crate::DsaError;

/// A last-in, first-out collection.
///
/// ```
/// use dsa::datastructures::stack::Stack;
///
/// let mut s = Stack::new();
/// s.push('a');
/// s.push('b');
/// assert_eq!(s.peek(), Ok(&'b'));
/// assert_eq!(s.pop(), Ok('b'));
/// assert_eq!(s.pop(), Ok('a'));
/// assert!(s.pop().is_err());
/// ```
#[derive(Debug, Clone, Default)]
pub struct Stack<T> {
    // Invariant: the last element of `items` is the top of the stack.
    items: Vec<T>,
}

impl<T> Stack<T> {
    /// Creates an empty stack. O(1).
    pub fn new() -> Self {
        Self { items: Vec::new() }
    }

    /// Puts `value` on top. O(1) amortised.
    pub fn push(&mut self, value: T) {
        self.items.push(value);
    }

    /// Removes and returns the top element. O(1).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the stack is empty.
    pub fn pop(&mut self) -> Result<T, DsaError> {
        self.items.pop().ok_or(DsaError::Empty)
    }

    /// Returns the top element without removing it. O(1).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the stack is empty.
    pub fn peek(&self) -> Result<&T, DsaError> {
        self.items.last().ok_or(DsaError::Empty)
    }

    /// Number of elements. O(1). (Called `size` in the fixtures.)
    pub fn len(&self) -> usize {
        self.items.len()
    }

    /// `true` when there is nothing to pop. O(1).
    pub fn is_empty(&self) -> bool {
        self.items.is_empty()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_stack_errors() {
        let mut s: Stack<i32> = Stack::new();
        assert!(s.is_empty());
        assert_eq!(s.len(), 0);
        assert_eq!(s.pop(), Err(DsaError::Empty));
        assert_eq!(s.peek(), Err(DsaError::Empty));
    }

    #[test]
    fn pops_in_reverse_push_order() {
        let mut s = Stack::new();
        for x in 1..=3 {
            s.push(x);
        }
        assert_eq!(s.peek(), Ok(&3));
        assert_eq!(s.pop(), Ok(3));
        assert_eq!(s.pop(), Ok(2));
        assert_eq!(s.len(), 1);
        assert!(!s.is_empty());
        assert_eq!(s.pop(), Ok(1));
        assert!(s.is_empty());
    }

    #[test]
    fn peek_does_not_remove() {
        let mut s = Stack::new();
        s.push("x");
        assert_eq!(s.peek(), Ok(&"x"));
        assert_eq!(s.peek(), Ok(&"x"));
        assert_eq!(s.len(), 1);
    }

    #[test]
    fn balanced_brackets_example() {
        // The textbook stack application: every closer must match the most
        // recent unmatched opener.
        fn balanced(text: &str) -> bool {
            let mut open = Stack::new();
            for c in text.chars() {
                match c {
                    '(' | '[' | '{' => open.push(c),
                    ')' | ']' | '}' => {
                        let expected = match c {
                            ')' => '(',
                            ']' => '[',
                            _ => '{',
                        };
                        if open.pop() != Ok(expected) {
                            return false;
                        }
                    }
                    _ => {}
                }
            }
            open.is_empty()
        }
        assert!(balanced("{[()()]}"));
        assert!(!balanced("([)]"));
        assert!(!balanced("(("));
    }
}
