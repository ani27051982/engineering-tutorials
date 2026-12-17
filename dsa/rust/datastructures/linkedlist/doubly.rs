//! # Doubly linked list
//!
//! Every node links to both neighbours (`prev` and `next`), and the list
//! keeps `head` and `tail`. The backward links are what the singly linked
//! list lacks: `pop_back` becomes O(1), the list can be walked from either
//! end, and a node can be unlinked knowing only the node itself.
//!
//! | Operation | Time |
//! |---|---|
//! | `push_front`, `push_back`, `pop_front`, `pop_back`, `peek_*`, `len` | O(1) |
//! | `get`, `insert`, `remove_at` | O(min(i, n − i)): walk from the nearer end |
//! | `find`, `remove(value)`, `reverse`, `to_vec`, `to_vec_reverse` | O(n) |
//!
//! Like the singly linked list, the nodes live in a `Vec` arena and a link
//! is a slot index (see the module docs of [`super`]): two links pointing
//! at the same node is exactly what a single-owner `Box` cannot express.
//!
//! The price of the extra link is that every rewiring must fix **both**
//! directions. Forgetting one is invisible to a head-to-tail walk, which is
//! why [`DoublyLinkedList::to_vec_reverse`] walks the `prev` links: the
//! shared fixtures compare both walks.
//!
//! Author: Animesh Kumar Dubey

use crate::DsaError;

/// Index of a node in the arena; plays the role of a pointer.
type Link = Option<usize>;

#[derive(Debug, Clone)]
struct Node<T> {
    value: T,
    prev: Link,
    next: Link,
}

/// A doubly linked list with O(1) access and removal at both ends.
///
/// Invariants (true after every public method returns):
/// * `head`, `tail` are both `None` exactly when `len == 0`.
/// * `head.prev` and `tail.next` are `None`.
/// * For every node `n` with a successor, `n.next.prev == n`.
/// * Following `next` from `head` visits `len` nodes and ends at `tail`.
///
/// ```
/// use dsa::datastructures::linkedlist::doubly::DoublyLinkedList;
///
/// let mut list: DoublyLinkedList<i32> = [1, 2, 4].into_iter().collect();
/// list.insert(2, 3).unwrap();
/// assert_eq!(list.to_vec(), vec![1, 2, 3, 4]);
/// assert_eq!(list.to_vec_reverse(), vec![4, 3, 2, 1]);
/// assert_eq!(list.pop_back(), Ok(4));
/// assert_eq!(list.get(1), Ok(&2));
/// ```
#[derive(Debug, Clone)]
pub struct DoublyLinkedList<T> {
    slots: Vec<Option<Node<T>>>,
    free: Vec<usize>,
    head: Link,
    tail: Link,
    len: usize,
}

impl<T> Default for DoublyLinkedList<T> {
    fn default() -> Self {
        Self::new()
    }
}

impl<T> DoublyLinkedList<T> {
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

    /// Adds `value` before the head. O(1).
    pub fn push_front(&mut self, value: T) {
        let index = self.allocate(Node {
            value,
            prev: None,
            next: self.head,
        });
        match self.head {
            Some(old_head) => self.node_mut(old_head).prev = Some(index),
            None => self.tail = Some(index),
        }
        self.head = Some(index);
        self.len += 1;
    }

    /// Adds `value` after the tail. O(1).
    pub fn push_back(&mut self, value: T) {
        let index = self.allocate(Node {
            value,
            prev: self.tail,
            next: None,
        });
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
        let head = self.head.ok_or(DsaError::Empty)?;
        Ok(self.unlink(head))
    }

    /// Removes and returns the last element. O(1): the tail's `prev` link
    /// names the new tail, no walk needed.
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the list is empty.
    pub fn pop_back(&mut self) -> Result<T, DsaError> {
        let tail = self.tail.ok_or(DsaError::Empty)?;
        Ok(self.unlink(tail))
    }

    /// The first element. O(1).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the list is empty.
    pub fn peek_front(&self) -> Result<&T, DsaError> {
        self.head
            .map(|i| &self.node(i).value)
            .ok_or(DsaError::Empty)
    }

    /// The last element. O(1).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the list is empty.
    pub fn peek_back(&self) -> Result<&T, DsaError> {
        self.tail
            .map(|i| &self.node(i).value)
            .ok_or(DsaError::Empty)
    }

    /// The element at position `index` (0 = head). O(min(i, n − i)).
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `index < len`.
    pub fn get(&self, index: usize) -> Result<&T, DsaError> {
        let slot = self.slot_at(index)?;
        Ok(&self.node(slot).value)
    }

    /// Inserts `value` so that it ends up at position `index`; `index == len`
    /// appends. O(min(i, n − i)).
    ///
    /// The new node sits between `before` and `after`, and four links change:
    /// `node.prev`, `node.next`, `before.next` and `after.prev`. Forgetting
    /// the last one is the classic bug: the forward walk looks right, but the
    /// backward walk skips the new node.
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `index <= len`.
    pub fn insert(&mut self, index: usize, value: T) -> Result<(), DsaError> {
        if index > self.len {
            return Err(DsaError::IndexOutOfBounds {
                index,
                len: self.len,
            });
        }
        if index == 0 {
            self.push_front(value);
            return Ok(());
        }
        if index == self.len {
            self.push_back(value);
            return Ok(());
        }
        let after = self.slot_at(index)?;
        let before = self.node(after).prev;
        let node = self.allocate(Node {
            value,
            prev: before,
            next: Some(after),
        });
        if let Some(b) = before {
            self.node_mut(b).next = Some(node);
        }
        self.node_mut(after).prev = Some(node);
        self.len += 1;
        Ok(())
    }

    /// Removes and returns the element at `index`. O(min(i, n − i)).
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `index < len`.
    pub fn remove_at(&mut self, index: usize) -> Result<T, DsaError> {
        let slot = self.slot_at(index)?;
        Ok(self.unlink(slot))
    }

    /// Reverses the list in place: swap `prev` and `next` in every node,
    /// then swap `head` and `tail`. O(n), no allocation.
    pub fn reverse(&mut self) {
        let mut cursor = self.head;
        while let Some(index) = cursor {
            let node = self.node_mut(index);
            std::mem::swap(&mut node.prev, &mut node.next);
            // After the swap the old `next` is stored in `prev`.
            cursor = node.prev;
        }
        std::mem::swap(&mut self.head, &mut self.tail);
    }

    /// Iterates from head to tail.
    pub fn iter(&self) -> Iter<'_, T> {
        Iter {
            list: self,
            cursor: self.head,
            forward: true,
        }
    }

    /// Iterates from tail to head, following the `prev` links.
    pub fn iter_rev(&self) -> Iter<'_, T> {
        Iter {
            list: self,
            cursor: self.tail,
            forward: false,
        }
    }

    /// Slot of the node at position `index`, walking from the nearer end.
    fn slot_at(&self, index: usize) -> Result<usize, DsaError> {
        if index >= self.len {
            return Err(DsaError::IndexOutOfBounds {
                index,
                len: self.len,
            });
        }
        let cursor = if index < self.len / 2 {
            let mut c = self.head;
            for _ in 0..index {
                c = c.and_then(|i| self.node(i).next);
            }
            c
        } else {
            let mut c = self.tail;
            for _ in 0..(self.len - 1 - index) {
                c = c.and_then(|i| self.node(i).prev);
            }
            c
        };
        // `index < len` guarantees the walk stayed on the list.
        cursor.ok_or(DsaError::IndexOutOfBounds {
            index,
            len: self.len,
        })
    }

    /// Detaches the node in `slot`, fixing the neighbours' links (or `head` /
    /// `tail` when there is no neighbour), and returns its value. O(1).
    fn unlink(&mut self, slot: usize) -> T {
        let node = self.release(slot);
        match node.prev {
            Some(p) => self.node_mut(p).next = node.next,
            None => self.head = node.next,
        }
        match node.next {
            Some(n) => self.node_mut(n).prev = node.prev,
            // Removing the last node: when it was also the first, both ends
            // become None here and above.
            None => self.tail = node.prev,
        }
        self.len -= 1;
        node.value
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

impl<T: PartialEq> DoublyLinkedList<T> {
    /// Position of the first element equal to `value`, or `None`. O(n).
    /// (The fixtures encode `None` as `-1`.)
    pub fn find(&self, value: &T) -> Option<usize> {
        self.iter().position(|item| item == value)
    }

    /// Removes the first element equal to `value`; returns whether one was
    /// found. O(n) to find it, O(1) to unlink it.
    pub fn remove(&mut self, value: &T) -> bool {
        let mut cursor = self.head;
        while let Some(index) = cursor {
            if self.node(index).value == *value {
                self.unlink(index);
                return true;
            }
            cursor = self.node(index).next;
        }
        false
    }
}

impl<T: Clone> DoublyLinkedList<T> {
    /// The values head to tail. O(n). (Called `to_list` in the fixtures.)
    pub fn to_vec(&self) -> Vec<T> {
        self.iter().cloned().collect()
    }

    /// The values tail to head, walking the `prev` links, so a broken back
    /// link shows up here even when [`to_vec`](Self::to_vec) looks right.
    /// O(n). (Called `to_list_reverse` in the fixtures.)
    pub fn to_vec_reverse(&self) -> Vec<T> {
        self.iter_rev().cloned().collect()
    }
}

impl<T> FromIterator<T> for DoublyLinkedList<T> {
    /// Builds a list with `push_back` for every item, keeping order.
    fn from_iter<I: IntoIterator<Item = T>>(iter: I) -> Self {
        let mut list = Self::new();
        for item in iter {
            list.push_back(item);
        }
        list
    }
}

/// Borrowing iterator over a [`DoublyLinkedList`], in either direction.
#[derive(Debug)]
pub struct Iter<'a, T> {
    list: &'a DoublyLinkedList<T>,
    cursor: Link,
    forward: bool,
}

impl<'a, T> Iterator for Iter<'a, T> {
    type Item = &'a T;

    fn next(&mut self) -> Option<Self::Item> {
        let index = self.cursor?;
        let node = self.list.node(index);
        self.cursor = if self.forward { node.next } else { node.prev };
        Some(&node.value)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Checks every structural invariant, not just the forward walk.
    fn assert_consistent<T: Clone + PartialEq + std::fmt::Debug>(list: &DoublyLinkedList<T>) {
        let forward = list.to_vec();
        let mut backward = list.to_vec_reverse();
        backward.reverse();
        assert_eq!(forward, backward, "prev links disagree with next links");
        assert_eq!(forward.len(), list.len());
        assert_eq!(list.head.is_none(), list.is_empty());
        assert_eq!(list.tail.is_none(), list.is_empty());
    }

    #[test]
    fn empty_list_errors() {
        let mut list: DoublyLinkedList<i32> = DoublyLinkedList::new();
        assert_eq!(list.pop_front(), Err(DsaError::Empty));
        assert_eq!(list.pop_back(), Err(DsaError::Empty));
        assert_eq!(list.peek_front(), Err(DsaError::Empty));
        assert_eq!(list.peek_back(), Err(DsaError::Empty));
        assert_eq!(
            list.get(0),
            Err(DsaError::IndexOutOfBounds { index: 0, len: 0 })
        );
        assert!(list.remove_at(0).is_err());
        assert!(list.insert(1, 5).is_err());
        assert!(!list.remove(&1));
        assert_eq!(list.find(&1), None);
        assert_consistent(&list);
    }

    #[test]
    fn pushes_and_pops_at_both_ends() {
        let mut list = DoublyLinkedList::new();
        list.push_back(2);
        list.push_front(1);
        list.push_back(3);
        assert_eq!(list.peek_front(), Ok(&1));
        assert_eq!(list.peek_back(), Ok(&3));
        assert_eq!(list.pop_back(), Ok(3));
        assert_eq!(list.pop_front(), Ok(1));
        assert_eq!(list.pop_back(), Ok(2));
        assert!(list.is_empty());
        assert_consistent(&list);
    }

    #[test]
    fn popping_the_only_node_clears_both_ends() {
        let mut list: DoublyLinkedList<i32> = [7].into_iter().collect();
        assert_eq!(list.pop_back(), Ok(7));
        assert_consistent(&list);
        list.push_back(8);
        assert_eq!(list.to_vec_reverse(), vec![8]);
    }

    #[test]
    fn insert_in_the_middle_fixes_back_links() {
        let mut list: DoublyLinkedList<i32> = [1, 2, 4, 5].into_iter().collect();
        list.insert(2, 3).unwrap();
        list.insert(0, 0).unwrap();
        list.insert(6, 6).unwrap();
        assert_eq!(list.to_vec(), vec![0, 1, 2, 3, 4, 5, 6]);
        assert_consistent(&list);
        assert_eq!(
            list.insert(8, 9),
            Err(DsaError::IndexOutOfBounds { index: 8, len: 7 })
        );
    }

    #[test]
    fn get_walks_from_the_nearer_end() {
        let list: DoublyLinkedList<i32> = (0..9).collect();
        for i in 0..9 {
            assert_eq!(list.get(i as usize), Ok(&i));
        }
        assert!(list.get(9).is_err());
    }

    #[test]
    fn remove_at_and_remove_value() {
        let mut list: DoublyLinkedList<i32> = [5, 7, 5, 9].into_iter().collect();
        assert_eq!(list.remove_at(3), Ok(9));
        assert!(list.remove(&5));
        assert_eq!(list.to_vec(), vec![7, 5]);
        assert_eq!(list.find(&5), Some(1));
        assert!(!list.remove(&42));
        assert_consistent(&list);
    }

    #[test]
    fn reverse_swaps_links_and_ends() {
        let mut list: DoublyLinkedList<i32> = (1..=4).collect();
        list.reverse();
        assert_eq!(list.to_vec(), vec![4, 3, 2, 1]);
        assert_eq!(list.peek_front(), Ok(&4));
        assert_eq!(list.peek_back(), Ok(&1));
        list.push_back(0);
        assert_eq!(list.to_vec_reverse(), vec![0, 1, 2, 3, 4]);
        assert_consistent(&list);
    }

    #[test]
    fn freed_slots_are_reused() {
        let mut list = DoublyLinkedList::new();
        for x in 0..100 {
            list.push_front(x);
            list.pop_back().unwrap();
        }
        assert!(list.slots.len() <= 1);
    }
}
