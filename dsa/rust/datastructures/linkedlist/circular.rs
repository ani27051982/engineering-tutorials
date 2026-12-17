//! # Circular singly linked list
//!
//! The last node links back to the first, so the nodes form a ring. The
//! list keeps **only a `tail` link**: `tail.next` is the head, so both ends
//! are still one step away. That makes a few operations unusually cheap:
//!
//! * `push_back` is `push_front` followed by `tail = tail.next` (the new
//!   node, already linked in after the tail, simply becomes the tail).
//! * `rotate(k)` moves the head forward by advancing `tail` `k mod n` steps;
//!   no node is relinked.
//! * Round-robin scheduling and the Josephus problem walk the ring forever
//!   without a special case at the end.
//!
//! | Operation | Time |
//! |---|---|
//! | `push_front`, `push_back`, `pop_front`, `peek_front`, `peek_back`, `len` | O(1) |
//! | `rotate(k)` | O(k mod n) |
//! | `cycle(n)` | O(n) for the n values asked for |
//! | `find`, `remove(value)`, `to_vec` | O(n) |
//! | `josephus(k)` | O(n·k) |
//!
//! There is no `pop_back` in O(1): like any singly linked list, finding the
//! node before the tail needs a full trip round the ring.
//!
//! The nodes live in a `Vec` arena, as in the other linked lists (see
//! [`super`]); a ring of `Box`es cannot exist at all, since the last node
//! would have to own the first.
//!
//! Author: Animesh Kumar Dubey

use crate::DsaError;
use std::num::NonZeroUsize;

#[derive(Debug, Clone)]
struct Node<T> {
    value: T,
    /// Never `None` while the node is in the ring: a ring has no end.
    next: usize,
}

/// A circular singly linked list that keeps only a tail link.
///
/// Invariants (true after every public method returns):
/// * `tail` is `None` exactly when `len == 0`.
/// * Following `next` from the tail returns to the tail after exactly `len`
///   steps; a single node links to itself.
///
/// ```
/// use dsa::datastructures::linkedlist::circular::CircularLinkedList;
/// use std::num::NonZeroUsize;
///
/// let mut ring: CircularLinkedList<i32> = (1..=5).collect();
/// ring.rotate(2);
/// assert_eq!(ring.to_vec(), vec![3, 4, 5, 1, 2]);
/// assert_eq!(ring.cycle(7), vec![3, 4, 5, 1, 2, 3, 4]);
///
/// let mut people: CircularLinkedList<i32> = (1..=7).collect();
/// let k = NonZeroUsize::new(3).unwrap();
/// assert_eq!(people.josephus(k), vec![3, 6, 2, 7, 5, 1, 4]);
/// assert!(people.is_empty());
/// ```
#[derive(Debug, Clone)]
pub struct CircularLinkedList<T> {
    slots: Vec<Option<Node<T>>>,
    free: Vec<usize>,
    tail: Option<usize>,
    len: usize,
}

impl<T> Default for CircularLinkedList<T> {
    fn default() -> Self {
        Self::new()
    }
}

impl<T> CircularLinkedList<T> {
    /// Creates an empty ring. O(1).
    pub fn new() -> Self {
        Self {
            slots: Vec::new(),
            free: Vec::new(),
            tail: None,
            len: 0,
        }
    }

    /// Number of elements. O(1). (Called `size` in the fixtures.)
    pub fn len(&self) -> usize {
        self.len
    }

    /// `true` when the ring is empty. O(1).
    pub fn is_empty(&self) -> bool {
        self.len == 0
    }

    /// Adds `value` as the new head, between the tail and the old head. O(1).
    pub fn push_front(&mut self, value: T) {
        match self.tail {
            None => {
                // A single node is its own successor.
                let index = self.allocate(Node { value, next: 0 });
                self.node_mut(index).next = index;
                self.tail = Some(index);
            }
            Some(tail) => {
                let head = self.node(tail).next;
                let index = self.allocate(Node { value, next: head });
                self.node_mut(tail).next = index;
            }
        }
        self.len += 1;
    }

    /// Adds `value` as the new tail. O(1): push it at the front, then move
    /// the tail one step forward onto it.
    pub fn push_back(&mut self, value: T) {
        self.push_front(value);
        if let Some(tail) = self.tail {
            self.tail = Some(self.node(tail).next);
        }
    }

    /// Removes and returns the head. O(1).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the ring is empty.
    pub fn pop_front(&mut self) -> Result<T, DsaError> {
        let tail = self.tail.ok_or(DsaError::Empty)?;
        Ok(self.remove_after(tail))
    }

    /// The head's value. O(1).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the ring is empty.
    pub fn peek_front(&self) -> Result<&T, DsaError> {
        let tail = self.tail.ok_or(DsaError::Empty)?;
        Ok(&self.node(self.node(tail).next).value)
    }

    /// The tail's value. O(1).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the ring is empty.
    pub fn peek_back(&self) -> Result<&T, DsaError> {
        let tail = self.tail.ok_or(DsaError::Empty)?;
        Ok(&self.node(tail).value)
    }

    /// Moves the head forward `k` steps: `[1,2,3,4,5]` rotated by 2 is
    /// `[3,4,5,1,2]`. Only the tail link moves, `k mod len` times, so
    /// `rotate(1_000_005)` on five elements costs no more than `rotate(0)`.
    /// A no-op on an empty ring. O(k mod n).
    ///
    /// `k` is a `usize`, so the "negative k" error of other languages cannot
    /// even be written here.
    pub fn rotate(&mut self, k: usize) {
        let Some(mut tail) = self.tail else {
            return;
        };
        for _ in 0..k % self.len {
            tail = self.node(tail).next;
        }
        self.tail = Some(tail);
    }

    /// Removes elements until the ring is empty, every `k`-th one, and
    /// returns them in elimination order (the Josephus problem).
    ///
    /// Counting starts at the head, which counts as 1; the `k`-th node is
    /// removed, and counting restarts at the node after it. Values 1..=7 with
    /// k = 3 give `[3, 6, 2, 7, 5, 1, 4]`. O(n·k).
    ///
    /// `k` is a [`NonZeroUsize`] because k = 0 has no meaning: the type
    /// rejects it before the method runs, the way `usize` rejects negatives.
    pub fn josephus(&mut self, k: NonZeroUsize) -> Vec<T> {
        let mut order = Vec::with_capacity(self.len);
        // `before` is the node just before the one counted as 1.
        let mut before = self.tail;
        while let Some(mut b) = before {
            for _ in 1..k.get() {
                b = self.node(b).next;
            }
            order.push(self.remove_after(b));
            // `b` is still in the ring unless the ring just became empty.
            before = self.tail.map(|_| b);
        }
        order
    }

    /// Iterates once round the ring, head first.
    pub fn iter(&self) -> Iter<'_, T> {
        Iter {
            list: self,
            cursor: self.tail.map(|t| self.node(t).next),
            remaining: self.len,
        }
    }

    /// Unlinks the node after `prev` and returns its value. O(1).
    ///
    /// The tail is the one node with a special role: if it is removed, its
    /// predecessor `prev` must become the tail, or `peek_back` and
    /// `push_back` would keep using a detached node.
    fn remove_after(&mut self, prev: usize) -> T {
        let victim = self.node(prev).next;
        if victim == prev {
            // The last node of the ring.
            self.tail = None;
        } else {
            let after = self.node(victim).next;
            self.node_mut(prev).next = after;
            if self.tail == Some(victim) {
                self.tail = Some(prev);
            }
        }
        self.len -= 1;
        self.release(victim).value
    }

    fn allocate(&mut self, node: Node<T>) -> usize {
        match self.free.pop() {
            Some(index) => {
                self.slots[index] = Some(node);
                index
            }
            None => {
                self.slots.push(Some(node));
                self.slots.len() - 1
            }
        }
    }

    fn release(&mut self, index: usize) -> Node<T> {
        self.free.push(index);
        self.slots[index]
            .take()
            .expect("invariant: a linked index always holds a node")
    }

    /// # Panics
    /// Only if an internal invariant is broken (a link to a freed slot),
    /// which would be a bug in this module, never a caller error.
    fn node(&self, index: usize) -> &Node<T> {
        self.slots[index]
            .as_ref()
            .expect("invariant: a linked index always holds a node")
    }

    fn node_mut(&mut self, index: usize) -> &mut Node<T> {
        self.slots[index]
            .as_mut()
            .expect("invariant: a linked index always holds a node")
    }
}

impl<T: PartialEq> CircularLinkedList<T> {
    /// Position from the head of the first element equal to `value`, or
    /// `None`. O(n). (The fixtures encode `None` as `-1`.)
    pub fn find(&self, value: &T) -> Option<usize> {
        self.iter().position(|item| item == value)
    }

    /// Removes the first element (counting from the head) equal to `value`;
    /// returns whether one was found. O(n).
    pub fn remove(&mut self, value: &T) -> bool {
        let Some(tail) = self.tail else {
            return false;
        };
        // Walk with the predecessor in hand: in a singly linked ring that is
        // what unlinking needs. The head's predecessor is the tail.
        let mut prev = tail;
        for _ in 0..self.len {
            let current = self.node(prev).next;
            if self.node(current).value == *value {
                self.remove_after(prev);
                return true;
            }
            prev = current;
        }
        false
    }
}

impl<T: Clone> CircularLinkedList<T> {
    /// The first `n` values met walking `next` from the head, wrapping round
    /// as often as needed: `[1,2,3]` with n = 7 gives `[1,2,3,1,2,3,1]`.
    /// An empty ring gives `[]`. O(n).
    pub fn cycle(&self, n: usize) -> Vec<T> {
        let Some(tail) = self.tail else {
            return Vec::new();
        };
        let mut out = Vec::with_capacity(n);
        let mut cursor = self.node(tail).next;
        for _ in 0..n {
            let node = self.node(cursor);
            out.push(node.value.clone());
            cursor = node.next;
        }
        out
    }

    /// The values once round, head first. O(n). (Called `to_list` in the
    /// fixtures.)
    pub fn to_vec(&self) -> Vec<T> {
        self.iter().cloned().collect()
    }
}

impl<T> FromIterator<T> for CircularLinkedList<T> {
    /// Builds a ring with `push_back` for every item, keeping order.
    fn from_iter<I: IntoIterator<Item = T>>(iter: I) -> Self {
        let mut list = Self::new();
        for item in iter {
            list.push_back(item);
        }
        list
    }
}

/// Borrowing iterator once round a [`CircularLinkedList`], head first.
///
/// A ring has no end, so the iterator counts the elements it still has to
/// yield instead of looking for a missing link.
#[derive(Debug)]
pub struct Iter<'a, T> {
    list: &'a CircularLinkedList<T>,
    cursor: Option<usize>,
    remaining: usize,
}

impl<'a, T> Iterator for Iter<'a, T> {
    type Item = &'a T;

    fn next(&mut self) -> Option<Self::Item> {
        if self.remaining == 0 {
            return None;
        }
        let node = self.list.node(self.cursor?);
        self.cursor = Some(node.next);
        self.remaining -= 1;
        Some(&node.value)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn k(value: usize) -> NonZeroUsize {
        NonZeroUsize::new(value).unwrap()
    }

    #[test]
    fn empty_ring() {
        let mut ring: CircularLinkedList<i32> = CircularLinkedList::new();
        assert_eq!(ring.pop_front(), Err(DsaError::Empty));
        assert_eq!(ring.peek_front(), Err(DsaError::Empty));
        assert_eq!(ring.peek_back(), Err(DsaError::Empty));
        ring.rotate(3);
        assert_eq!(ring.cycle(4), Vec::<i32>::new());
        assert_eq!(ring.josephus(k(2)), Vec::<i32>::new());
        assert_eq!(ring.find(&1), None);
        assert!(!ring.remove(&1));
        assert!(ring.to_vec().is_empty());
    }

    #[test]
    fn single_node_points_to_itself() {
        let mut ring = CircularLinkedList::new();
        ring.push_back(9);
        assert_eq!(ring.cycle(3), vec![9, 9, 9]);
        assert_eq!(ring.peek_front(), ring.peek_back());
        assert_eq!(ring.pop_front(), Ok(9));
        assert!(ring.tail.is_none());
        ring.push_back(1);
        assert_eq!(ring.to_vec(), vec![1]);
    }

    #[test]
    fn push_front_and_back() {
        let mut ring = CircularLinkedList::new();
        ring.push_back(2);
        ring.push_front(1);
        ring.push_back(3);
        assert_eq!(ring.to_vec(), vec![1, 2, 3]);
        assert_eq!(ring.peek_front(), Ok(&1));
        assert_eq!(ring.peek_back(), Ok(&3));
        assert_eq!(ring.pop_front(), Ok(1));
        assert_eq!(ring.cycle(5), vec![2, 3, 2, 3, 2]);
    }

    #[test]
    fn rotate_uses_k_mod_len() {
        let mut ring: CircularLinkedList<i32> = (1..=5).collect();
        ring.rotate(13);
        assert_eq!(ring.to_vec(), vec![4, 5, 1, 2, 3]);
        ring.rotate(0);
        assert_eq!(ring.peek_back(), Ok(&3));
        ring.rotate(usize::MAX); // usize::MAX % 5 == 0
        assert_eq!(ring.to_vec(), vec![4, 5, 1, 2, 3]);
    }

    #[test]
    fn removing_the_tail_moves_tail_back() {
        let mut ring: CircularLinkedList<i32> = (1..=3).collect();
        assert!(ring.remove(&3));
        assert_eq!(ring.peek_back(), Ok(&2));
        ring.push_back(4);
        assert_eq!(ring.to_vec(), vec![1, 2, 4]);
        assert_eq!(ring.find(&4), Some(2));
    }

    #[test]
    fn josephus_empties_the_ring() {
        let mut ring: CircularLinkedList<i32> = (1..=7).collect();
        assert_eq!(ring.josephus(k(3)), vec![3, 6, 2, 7, 5, 1, 4]);
        assert!(ring.is_empty());
        let mut ring: CircularLinkedList<i32> = (1..=4).collect();
        assert_eq!(ring.josephus(k(1)), vec![1, 2, 3, 4]);
        let mut ring: CircularLinkedList<i32> = (1..=2).collect();
        assert_eq!(ring.josephus(k(5)), vec![1, 2]);
        ring.push_back(10);
        assert_eq!(ring.to_vec(), vec![10]);
    }
}
