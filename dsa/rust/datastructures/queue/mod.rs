//! # Queue (first in, first out) on a circular buffer
//!
//! Elements leave in the order they arrived. A naive array queue that
//! removes from index 0 shifts every element on each dequeue (O(n)). A
//! **circular buffer** avoids that: `head` marks the front, and the back is
//! `head + len` wrapped around the end of the buffer with `%`. Dequeue just
//! moves `head` forward.
//!
//! When the buffer is full it doubles. The elements may be *wrapped* (the
//! front is near the end of the buffer and the back has wrapped to the start),
//! so growing copies them out in queue order ("unrolls" them) into slots
//! `0..len` of the new buffer and resets `head` to 0. Copying the slots
//! verbatim instead is the classic bug that scrambles the order.
//!
//! | Operation | Time |
//! |---|---|
//! | `enqueue` | O(1) amortised (O(n) on the call that grows) |
//! | `dequeue`, `peek`, `len`, `is_empty` | O(1) |
//!
//! Variant in this folder: [`deque`], a double-ended queue on the same kind
//! of ring buffer.
//!
//! Author: Animesh Kumar Dubey

use crate::DsaError;

pub mod deque;

/// Number of slots a new queue starts with.
pub const INITIAL_CAPACITY: usize = 4;

/// A first-in, first-out queue stored in a growable ring buffer.
///
/// Invariants (true after every public method returns):
/// * `head < buffer.len()` and `len <= buffer.len()`.
/// * The element at queue position `k` (0 = front) is in slot
///   `(head + k) % buffer.len()` for every `k < len`; those slots are
///   `Some` and all others are `None`.
///
/// ```
/// use dsa::datastructures::queue::Queue;
///
/// let mut q = Queue::new();
/// q.enqueue("first");
/// q.enqueue("second");
/// assert_eq!(q.peek(), Ok(&"first"));
/// assert_eq!(q.dequeue(), Ok("first"));
/// assert_eq!(q.len(), 1);
/// ```
#[derive(Debug, Clone)]
pub struct Queue<T> {
    buffer: Box<[Option<T>]>,
    head: usize,
    len: usize,
}

impl<T> Default for Queue<T> {
    fn default() -> Self {
        Self::new()
    }
}

impl<T> Queue<T> {
    /// Creates an empty queue with [`INITIAL_CAPACITY`] slots. O(1).
    pub fn new() -> Self {
        Self {
            buffer: Self::empty_buffer(INITIAL_CAPACITY),
            head: 0,
            len: 0,
        }
    }

    /// Adds `value` at the back. O(1) amortised.
    pub fn enqueue(&mut self, value: T) {
        if self.len == self.buffer.len() {
            self.grow();
        }
        let back = (self.head + self.len) % self.buffer.len();
        self.buffer[back] = Some(value);
        self.len += 1;
    }

    /// Removes and returns the front element. O(1).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the queue is empty.
    pub fn dequeue(&mut self) -> Result<T, DsaError> {
        if self.len == 0 {
            return Err(DsaError::Empty);
        }
        let value = self.buffer[self.head].take();
        self.head = (self.head + 1) % self.buffer.len();
        self.len -= 1;
        // By the invariant the front slot is Some; `ok_or` keeps this panic-free.
        value.ok_or(DsaError::Empty)
    }

    /// Returns the front element without removing it. O(1).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the queue is empty.
    pub fn peek(&self) -> Result<&T, DsaError> {
        if self.len == 0 {
            return Err(DsaError::Empty);
        }
        self.buffer[self.head].as_ref().ok_or(DsaError::Empty)
    }

    /// Number of queued elements. O(1). (Called `size` in the fixtures.)
    pub fn len(&self) -> usize {
        self.len
    }

    /// `true` when nothing is queued. O(1).
    pub fn is_empty(&self) -> bool {
        self.len == 0
    }

    /// Number of slots in the ring buffer. Doubles when full. O(1).
    pub fn capacity(&self) -> usize {
        self.buffer.len()
    }

    /// Doubles the buffer and unrolls the (possibly wrapped) contents so the
    /// front lands in slot 0. O(n).
    fn grow(&mut self) {
        let old_capacity = self.buffer.len();
        let mut bigger = Self::empty_buffer(old_capacity * 2);
        // Walk the queue in logical order, not the old buffer in slot order.
        for (k, slot) in bigger.iter_mut().take(self.len).enumerate() {
            *slot = self.buffer[(self.head + k) % old_capacity].take();
        }
        self.buffer = bigger;
        self.head = 0;
    }

    fn empty_buffer(capacity: usize) -> Box<[Option<T>]> {
        (0..capacity).map(|_| None).collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_queue_errors() {
        let mut q: Queue<i32> = Queue::new();
        assert!(q.is_empty());
        assert_eq!(q.dequeue(), Err(DsaError::Empty));
        assert_eq!(q.peek(), Err(DsaError::Empty));
    }

    #[test]
    fn dequeues_in_arrival_order() {
        let mut q = Queue::new();
        for x in 1..=3 {
            q.enqueue(x);
        }
        assert_eq!(q.peek(), Ok(&1));
        assert_eq!(q.dequeue(), Ok(1));
        assert_eq!(q.dequeue(), Ok(2));
        assert_eq!(q.len(), 1);
        assert_eq!(q.dequeue(), Ok(3));
        assert!(q.is_empty());
    }

    #[test]
    fn head_wraps_around_without_growing() {
        let mut q = Queue::new();
        // Cycle many elements through a queue that never holds more than 3.
        for x in 0..50 {
            q.enqueue(x);
            if q.len() == 3 {
                assert_eq!(q.dequeue(), Ok(x - 2));
            }
        }
        assert_eq!(q.capacity(), 4);
    }

    #[test]
    fn grow_while_wrapped_keeps_order() {
        let mut q = Queue::new();
        for x in 1..=3 {
            q.enqueue(x);
        }
        q.dequeue().unwrap();
        q.dequeue().unwrap();
        // head is now 2; these pushes wrap to slots 0 and 1, then force a grow.
        for x in 4..=8 {
            q.enqueue(x);
        }
        assert_eq!(q.capacity(), 8);
        let drained: Vec<i32> = std::iter::from_fn(|| q.dequeue().ok()).collect();
        assert_eq!(drained, vec![3, 4, 5, 6, 7, 8]);
    }
}
