//! # Singly linked list with head and tail
//!
//! Each node holds a value and a link to the next node. Keeping a `tail`
//! link as well as `head` makes `push_back` O(1); because links only point
//! forward, `pop_back` still has to walk from the head to find the new tail.
//!
//! | Operation | Time |
//! |---|---|
//! | `push_front`, `push_back`, `pop_front`, `peek_front` | O(1) |
//! | `pop_back` | O(n) (find the node before the tail) |
//! | `find`, `remove(value)` | O(n) |
//! | `reverse` | O(n) time, O(1) extra space |
//!
//! ## Why the nodes live in a `Vec` (an "arena")
//!
//! In Java or Python a tail pointer is just a second reference to the last
//! node. In Rust a `Box` has exactly one owner, so a second pointer to the
//! same node needs `Rc<RefCell<_>>` or `unsafe` raw pointers. This lesson
//! uses the third common answer: nodes are stored in a `Vec`, and a "pointer"
//! is the node's index in that `Vec`. All the classic pointer manipulation
//! (`next` links, rewiring during `remove` and `reverse`) is unchanged; only
//! the address is an index instead of a memory address. Freed slots are
//! recycled through a free list so memory does not grow without bound.
//!
//! ## Variants in this folder
//!
//! * [`doubly`]: links in both directions, O(1) at both ends.
//! * [`circular`]: a singly linked ring that keeps only a tail link.
//!
//! Author: Animesh Kumar Dubey

use crate::DsaError;

pub mod circular;
pub mod doubly;

/// Index of a node inside [`LinkedList::slots`]; plays the role of a pointer.
type Link = Option<usize>;

#[derive(Debug, Clone)]
struct Node<T> {
    value: T,
    next: Link,
}

/// A singly linked list with O(1) access to both ends.
///
/// Invariants (true after every public method returns):
/// * `head` is `None` exactly when `tail` is `None` exactly when `len == 0`.
/// * Following `next` from `head` visits `len` nodes and ends at `tail`,
///   whose `next` is `None`.
/// * Every index in `free` points at a `None` slot and is not reachable
///   from `head`.
///
/// ```
/// use dsa::datastructures::linkedlist::LinkedList;
///
/// let mut list = LinkedList::new();
/// list.push_back(2);
/// list.push_front(1);
/// list.push_back(3);
/// list.reverse();
/// assert_eq!(list.to_vec(), vec![3, 2, 1]);
/// assert_eq!(list.pop_back(), Ok(1));
/// assert_eq!(list.find(&2), Some(1));
/// ```
#[derive(Debug, Clone)]
pub struct LinkedList<T> {
    slots: Vec<Option<Node<T>>>,
    free: Vec<usize>,
    head: Link,
    tail: Link,
    len: usize,
}

impl<T> Default for LinkedList<T> {
    fn default() -> Self {
        Self::new()
    }
}

impl<T> LinkedList<T> {
    /// Creates an empty list. O(1).
    pub fn new() -> Self {
        Self {
            slots: Vec::new(),
            free: Vec::new(),
            head: None,
            tail: None,
            len: 0,
        }
    }

    /// Number of elements. O(1). (Called `size` in the fixtures.)
    pub fn len(&self) -> usize {
        self.len
    }

    /// `true` when the list has no elements. O(1).
    pub fn is_empty(&self) -> bool {
        self.len == 0
    }

    /// Adds `value` before the current head. O(1).
    pub fn push_front(&mut self, value: T) {
        let index = self.allocate(Node {
            value,
            next: self.head,
        });
        self.head = Some(index);
        if self.tail.is_none() {
            // The first node is both ends of the list.
            self.tail = Some(index);
        }
        self.len += 1;
    }

    /// Adds `value` after the current tail. O(1) thanks to the tail link.
    pub fn push_back(&mut self, value: T) {
        let index = self.allocate(Node { value, next: None });
        match self.tail {
            Some(old_tail) => self.node_mut(old_tail).next = Some(index),
            None => self.head = Some(index),
        }
        self.tail = Some(index);
        self.len += 1;
    }

    /// Removes and returns the first element. O(1).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the list is empty.
    pub fn pop_front(&mut self) -> Result<T, DsaError> {
        let old_head = self.head.ok_or(DsaError::Empty)?;
        let node = self.release(old_head);
        self.head = node.next;
        if self.head.is_none() {
            // Forgetting this leaves `tail` pointing at a freed slot: the
            // classic linked-list bug the fixtures guard against.
            self.tail = None;
        }
        self.len -= 1;
        Ok(node.value)
    }

    /// Removes and returns the last element. O(n): a singly linked list has
    /// no backward link, so we walk from the head to the node before the tail.
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the list is empty.
    pub fn pop_back(&mut self) -> Result<T, DsaError> {
        let old_tail = self.tail.ok_or(DsaError::Empty)?;
        if self.head == self.tail {
            return self.pop_front();
        }
        // Find the predecessor of the tail; it becomes the new tail.
        let mut cursor = self.head;
        let mut new_tail = None;
        while let Some(index) = cursor {
            if self.node(index).next == Some(old_tail) {
                new_tail = Some(index);
                break;
            }
            cursor = self.node(index).next;
        }
        if let Some(index) = new_tail {
            self.node_mut(index).next = None;
        }
        self.tail = new_tail;
        self.len -= 1;
        Ok(self.release(old_tail).value)
    }

    /// Returns a reference to the first element. O(1).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the list is empty.
    pub fn peek_front(&self) -> Result<&T, DsaError> {
        self.head
            .map(|index| &self.node(index).value)
            .ok_or(DsaError::Empty)
    }

    /// Reverses the list in place by flipping every `next` link. O(n) time,
    /// O(1) extra space: no node is moved or copied, only links change.
    pub fn reverse(&mut self) {
        let mut previous: Link = None;
        let mut current = self.head;
        while let Some(index) = current {
            // Save the rest of the list before the link is overwritten.
            let next = self.node(index).next;
            self.node_mut(index).next = previous;
            previous = Some(index);
            current = next;
        }
        // The old head is now the last node.
        self.tail = self.head;
        self.head = previous;
    }

    /// Iterates from head to tail.
    pub fn iter(&self) -> Iter<'_, T> {
        Iter {
            list: self,
            cursor: self.head,
        }
    }

    /// Stores `node` in a free slot (reusing one if possible) and returns its index.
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

    /// Takes the node out of its slot and puts the slot on the free list.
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

impl<T: PartialEq> LinkedList<T> {
    /// Position (0-based) of the first element equal to `value`, or `None`.
    /// O(n). (The fixtures encode `None` as `-1`.)
    pub fn find(&self, value: &T) -> Option<usize> {
        self.iter().position(|item| item == value)
    }

    /// Unlinks the first node equal to `value`. Returns whether one was found.
    /// O(n).
    pub fn remove(&mut self, value: &T) -> bool {
        let mut previous: Link = None;
        let mut current = self.head;
        while let Some(index) = current {
            let next = self.node(index).next;
            if self.node(index).value == *value {
                // Bypass the node: whoever pointed at it now points past it.
                match previous {
                    Some(p) => self.node_mut(p).next = next,
                    None => self.head = next,
                }
                if self.tail == Some(index) {
                    self.tail = previous;
                }
                self.release(index);
                self.len -= 1;
                return true;
            }
            previous = Some(index);
            current = next;
        }
        false
    }
}

impl<T: Clone> LinkedList<T> {
    /// Copies the elements into a `Vec`, head first. O(n).
    /// (Called `to_list` in the fixtures.)
    pub fn to_vec(&self) -> Vec<T> {
        self.iter().cloned().collect()
    }
}

impl<T> FromIterator<T> for LinkedList<T> {
    /// Builds a list by calling `push_back` for every item, keeping order.
    fn from_iter<I: IntoIterator<Item = T>>(iter: I) -> Self {
        let mut list = Self::new();
        for item in iter {
            list.push_back(item);
        }
        list
    }
}

/// Borrowing iterator over a [`LinkedList`], head to tail.
#[derive(Debug)]
pub struct Iter<'a, T> {
    list: &'a LinkedList<T>,
    cursor: Link,
}

impl<'a, T> Iterator for Iter<'a, T> {
    type Item = &'a T;

    fn next(&mut self) -> Option<Self::Item> {
        let index = self.cursor?;
        let node = self.list.node(index);
        self.cursor = node.next;
        Some(&node.value)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_list_errors_on_removal_and_peek() {
        let mut list: LinkedList<i32> = LinkedList::new();
        assert!(list.is_empty());
        assert_eq!(list.pop_front(), Err(DsaError::Empty));
        assert_eq!(list.pop_back(), Err(DsaError::Empty));
        assert_eq!(list.peek_front(), Err(DsaError::Empty));
    }

    #[test]
    fn push_both_ends_keeps_order() {
        let mut list = LinkedList::new();
        list.push_back(2);
        list.push_front(1);
        list.push_back(3);
        assert_eq!(list.to_vec(), vec![1, 2, 3]);
        assert_eq!(list.peek_front(), Ok(&1));
        assert_eq!(list.len(), 3);
    }

    #[test]
    fn popping_to_empty_resets_tail() {
        let mut list: LinkedList<i32> = [1, 2].into_iter().collect();
        assert_eq!(list.pop_back(), Ok(2));
        assert_eq!(list.pop_back(), Ok(1));
        // A stale tail would make this push link from a freed node.
        list.push_back(3);
        assert_eq!(list.to_vec(), vec![3]);
        assert_eq!(list.pop_front(), Ok(3));
        list.push_back(4);
        assert_eq!(list.to_vec(), vec![4]);
    }

    #[test]
    fn find_and_remove_first_occurrence() {
        let mut list: LinkedList<i32> = [5, 7, 5, 9].into_iter().collect();
        assert_eq!(list.find(&5), Some(0));
        assert_eq!(list.find(&9), Some(3));
        assert_eq!(list.find(&42), None);
        assert!(list.remove(&5));
        assert!(!list.remove(&42));
        assert_eq!(list.to_vec(), vec![7, 5, 9]);
    }

    #[test]
    fn removing_the_tail_updates_tail() {
        let mut list: LinkedList<i32> = [1, 2, 3].into_iter().collect();
        assert!(list.remove(&3));
        list.push_back(4);
        assert_eq!(list.to_vec(), vec![1, 2, 4]);
    }

    #[test]
    fn reverse_flips_links_and_swaps_ends() {
        let mut list: LinkedList<i32> = (1..=4).collect();
        list.reverse();
        assert_eq!(list.to_vec(), vec![4, 3, 2, 1]);
        assert_eq!(list.peek_front(), Ok(&4));
        // The new tail must be the old head, or push_back would misplace 0.
        list.push_back(0);
        assert_eq!(list.to_vec(), vec![4, 3, 2, 1, 0]);
    }

    #[test]
    fn reverse_of_empty_and_single_is_a_no_op() {
        let mut empty: LinkedList<i32> = LinkedList::new();
        empty.reverse();
        assert!(empty.is_empty());
        let mut one: LinkedList<i32> = [7].into_iter().collect();
        one.reverse();
        assert_eq!(one.to_vec(), vec![7]);
    }

    #[test]
    fn freed_slots_are_reused() {
        let mut list = LinkedList::new();
        for round in 0..100 {
            list.push_back(round);
            list.pop_front().unwrap();
        }
        assert!(list.slots.len() <= 1, "arena should recycle slots");
    }
}
