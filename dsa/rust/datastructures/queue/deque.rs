//! # Deque (double-ended queue) on a circular buffer
//!
//! The FIFO [`Queue`](super::Queue) adds at the back and removes at the
//! front. A deque does both at **both** ends, still in O(1), with the same
//! ring buffer: element `i` (0 = front) lives in slot
//! `(head + i) mod capacity`.
//!
//! * `push_back` writes slot `(head + len) mod capacity`.
//! * `push_front` first moves `head` one slot *back*:
//!   `head = (head − 1) mod capacity`, using a **floored** modulo so that
//!   slot 0 wraps to the last slot. With `usize` there is no negative
//!   number at all, so this module writes it as
//!   `(head + capacity − 1) % capacity`; in C, Java, Go or JavaScript a
//!   plain `(head - 1) % capacity` would give −1.
//! * `pop_back` reads slot `(head + len − 1) mod capacity`.
//!
//! Capacity starts at 4 and doubles when a push finds the buffer full; it
//! never shrinks. Growing copies the elements **in deque order** into slots
//! `0..len` and resets `head` to 0, exactly like the queue lesson.
//!
//! | Operation | Time |
//! |---|---|
//! | `push_front`, `push_back` | O(1) amortised (O(n) on the call that grows) |
//! | `pop_*`, `peek_*`, `get`, `len`, `is_empty`, `capacity` | O(1) |
//! | `to_vec` | O(n) |
//!
//! `std::collections::VecDeque` is the production version of this idea.
//!
//! Author: Animesh Kumar Dubey

use super::INITIAL_CAPACITY;
use crate::DsaError;

/// A double-ended queue stored in a growable ring buffer.
///
/// Invariants (true after every public method returns):
/// * `head < buffer.len()` and `len <= buffer.len()`.
/// * Element `i` is in slot `(head + i) % buffer.len()` for `i < len`;
///   those slots are `Some` and every other slot is `None`.
///
/// ```
/// use dsa::datastructures::queue::deque::Deque;
///
/// let mut d = Deque::new();
/// d.push_back(2);
/// d.push_front(1);
/// d.push_back(3);
/// assert_eq!(d.to_vec(), vec![1, 2, 3]);
/// assert_eq!(d.pop_back(), Ok(3));
/// assert_eq!(d.pop_front(), Ok(1));
/// assert_eq!(d.get(0), Ok(&2));
/// ```
#[derive(Debug, Clone)]
pub struct Deque<T> {
    buffer: Box<[Option<T>]>,
    head: usize,
    len: usize,
}

impl<T> Default for Deque<T> {
    fn default() -> Self {
        Self::new()
    }
}

impl<T> Deque<T> {
    /// Creates an empty deque with [`INITIAL_CAPACITY`] (4) slots. O(1).
    pub fn new() -> Self {
        Self {
            buffer: Self::empty_buffer(INITIAL_CAPACITY),
            head: 0,
            len: 0,
        }
    }

    /// Number of elements. O(1). (Called `size` in the fixtures.)
    pub fn len(&self) -> usize {
        self.len
    }

    /// `true` when the deque is empty. O(1).
    pub fn is_empty(&self) -> bool {
        self.len == 0
    }

    /// Number of slots in the ring buffer. Starts at 4, doubles, never
    /// shrinks. O(1).
    pub fn capacity(&self) -> usize {
        self.buffer.len()
    }

    /// Adds `value` at the back. O(1) amortised.
    pub fn push_back(&mut self, value: T) {
        if self.len == self.buffer.len() {
            self.grow();
        }
        let slot = self.physical(self.len);
        self.buffer[slot] = Some(value);
        self.len += 1;
    }

    /// Adds `value` at the front. O(1) amortised.
    pub fn push_front(&mut self, value: T) {
        if self.len == self.buffer.len() {
            self.grow();
        }
        // Floored "head - 1": slot 0 wraps round to the last slot.
        let capacity = self.buffer.len();
        self.head = (self.head + capacity - 1) % capacity;
        self.buffer[self.head] = Some(value);
        self.len += 1;
    }

    /// Removes and returns the front element. O(1).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the deque is empty.
    pub fn pop_front(&mut self) -> Result<T, DsaError> {
        if self.len == 0 {
            return Err(DsaError::Empty);
        }
        let value = self.buffer[self.head].take();
        self.head = (self.head + 1) % self.buffer.len();
        self.len -= 1;
        value.ok_or(DsaError::Empty)
    }

    /// Removes and returns the back element. O(1).
    ///
    /// The back is slot `(head + len − 1) mod capacity`; using `len − 1`
    /// without `head` (or `head + len` without the `− 1`) reads the wrong
    /// slot as soon as the deque has wrapped.
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the deque is empty.
    pub fn pop_back(&mut self) -> Result<T, DsaError> {
        if self.len == 0 {
            return Err(DsaError::Empty);
        }
        let slot = self.physical(self.len - 1);
        self.len -= 1;
        self.buffer[slot].take().ok_or(DsaError::Empty)
    }

    /// The front element. O(1).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the deque is empty.
    pub fn peek_front(&self) -> Result<&T, DsaError> {
        self.get(0).map_err(|_| DsaError::Empty)
    }

    /// The back element. O(1).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the deque is empty.
    pub fn peek_back(&self) -> Result<&T, DsaError> {
        match self.len {
            0 => Err(DsaError::Empty),
            len => self.get(len - 1),
        }
    }

    /// The `index`-th element from the front. O(1).
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `index < len`.
    pub fn get(&self, index: usize) -> Result<&T, DsaError> {
        let out_of_bounds = DsaError::IndexOutOfBounds {
            index,
            len: self.len,
        };
        if index >= self.len {
            return Err(out_of_bounds);
        }
        self.buffer[self.physical(index)]
            .as_ref()
            .ok_or(out_of_bounds)
    }

    /// Iterates front to back.
    pub fn iter(&self) -> impl Iterator<Item = &T> + '_ {
        (0..self.len).filter_map(move |i| self.buffer[self.physical(i)].as_ref())
    }

    /// Buffer slot of logical position `i`.
    fn physical(&self, i: usize) -> usize {
        (self.head + i) % self.buffer.len()
    }

    /// Doubles the buffer and unrolls the (possibly wrapped) contents so the
    /// front lands in slot 0. O(n).
    fn grow(&mut self) {
        let mut bigger = Self::empty_buffer(self.buffer.len() * 2);
        for (i, slot) in bigger.iter_mut().take(self.len).enumerate() {
            let old = self.physical(i);
            *slot = self.buffer[old].take();
        }
        self.buffer = bigger;
        self.head = 0;
    }

    fn empty_buffer(capacity: usize) -> Box<[Option<T>]> {
        (0..capacity).map(|_| None).collect()
    }
}

impl<T: Clone> Deque<T> {
    /// The elements front to back. O(n). (Called `to_list` in the fixtures.)
    pub fn to_vec(&self) -> Vec<T> {
        self.iter().cloned().collect()
    }
}

impl<T> FromIterator<T> for Deque<T> {
    /// Builds a deque with `push_back` for every item, keeping order.
    fn from_iter<I: IntoIterator<Item = T>>(iter: I) -> Self {
        let mut deque = Self::new();
        for item in iter {
            deque.push_back(item);
        }
        deque
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_deque_errors() {
        let mut d: Deque<i32> = Deque::new();
        assert!(d.is_empty());
        assert_eq!(d.capacity(), 4);
        assert_eq!(d.pop_front(), Err(DsaError::Empty));
        assert_eq!(d.pop_back(), Err(DsaError::Empty));
        assert_eq!(d.peek_front(), Err(DsaError::Empty));
        assert_eq!(d.peek_back(), Err(DsaError::Empty));
        assert_eq!(
            d.get(0),
            Err(DsaError::IndexOutOfBounds { index: 0, len: 0 })
        );
    }

    #[test]
    fn push_front_wraps_below_zero() {
        let mut d = Deque::new();
        d.push_front(1); // head 0 -> 3
        assert_eq!(d.head, 3);
        d.push_front(0);
        d.push_back(2);
        assert_eq!(d.to_vec(), vec![0, 1, 2]);
        assert_eq!(d.capacity(), 4);
    }

    #[test]
    fn grow_while_wrapped_keeps_order() {
        let mut d = Deque::new();
        for x in [3, 2, 1] {
            d.push_front(x);
        }
        d.push_back(4); // full and wrapped
        d.push_back(5); // grows
        assert_eq!(d.capacity(), 8);
        assert_eq!(d.to_vec(), vec![1, 2, 3, 4, 5]);
        assert_eq!(d.head, 0);
    }

    #[test]
    fn pop_back_after_wrapping() {
        let mut d: Deque<i32> = (1..=3).collect();
        d.pop_front().unwrap();
        d.pop_front().unwrap();
        d.push_back(4);
        d.push_back(5); // wraps to slot 0
        assert_eq!(d.peek_back(), Ok(&5));
        assert_eq!(d.pop_back(), Ok(5));
        assert_eq!(d.pop_back(), Ok(4));
        assert_eq!(d.pop_back(), Ok(3));
        assert!(d.is_empty());
    }

    #[test]
    fn works_as_stack_and_queue() {
        let mut d = Deque::new();
        for x in 0..20 {
            d.push_back(x);
        }
        assert_eq!(d.capacity(), 32);
        assert_eq!(d.get(19), Ok(&19));
        assert!(d.get(20).is_err());
        assert_eq!(d.pop_back(), Ok(19)); // stack end
        assert_eq!(d.pop_front(), Ok(0)); // queue end
        assert_eq!(d.len(), 18);
    }
}
