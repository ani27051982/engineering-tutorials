//! A doubly linked list stored in a slab, with the byte size of its items.
//!
//! Every policy in this lesson is built from one or more of these queues.
//! The list hands out indexes instead of pointers, so a policy's map can
//! point at a node, SIEVE's hand can rest on one, and removing a node from
//! the middle is O(1).
//!
//! Each node also has a small **reference counter** in an atomic byte. SIEVE
//! uses it as its visited bit and S3-FIFO as its 2-bit frequency. It is
//! atomic because that is the whole point of those two policies: a hit only
//! has to change this byte, so it needs a shared reference to the list, not
//! an exclusive one.
//!
//! Author: Animesh Kumar Dubey

use crate::policy::Item;
use std::sync::atomic::{AtomicU8, Ordering};

/// Marks "no node" in links.
const NIL: usize = usize::MAX;

#[derive(Debug)]
struct Node {
    item: Item,
    refs: AtomicU8,
    prev: usize,
    next: usize,
}

/// A queue of [`Item`]s: new items enter at the head, the oldest is at the tail.
#[derive(Debug)]
pub struct List {
    nodes: Vec<Node>,
    free: Vec<usize>,
    head: usize,
    tail: usize,
    len: usize,
    bytes: u64,
}

impl Default for List {
    fn default() -> Self {
        List {
            nodes: Vec::new(),
            free: Vec::new(),
            head: NIL,
            tail: NIL,
            len: 0,
            bytes: 0,
        }
    }
}

fn some(i: usize) -> Option<usize> {
    (i != NIL).then_some(i)
}

impl List {
    /// Items in the list.
    pub fn len(&self) -> usize {
        self.len
    }

    /// True if there are no items.
    pub fn is_empty(&self) -> bool {
        self.len == 0
    }

    /// Total size of the items, in bytes.
    pub fn bytes(&self) -> u64 {
        self.bytes
    }

    /// The oldest node.
    pub fn tail(&self) -> Option<usize> {
        some(self.tail)
    }

    /// The neighbour of node `i` on the head (newer) side.
    pub fn toward_head(&self, i: usize) -> Option<usize> {
        some(self.nodes[i].prev)
    }

    /// The item at node `i`.
    pub fn item(&self, i: usize) -> Item {
        self.nodes[i].item
    }

    /// The reference counter of node `i`.
    pub fn refs(&self, i: usize) -> u8 {
        self.nodes[i].refs.load(Ordering::Relaxed)
    }

    /// Set the reference counter of node `i` (shared access is enough).
    ///
    /// The store is relaxed and may lose a concurrent increment. That is
    /// fine: the counter is a hint about popularity, never about correctness.
    pub fn set_refs(&self, i: usize, v: u8) {
        self.nodes[i].refs.store(v, Ordering::Relaxed);
    }

    /// Add `item` at the head with its counter at 0; returns its node.
    pub fn push_head(&mut self, item: Item) -> usize {
        let node = Node {
            item,
            refs: AtomicU8::new(0),
            prev: NIL,
            next: NIL,
        };
        let i = match self.free.pop() {
            Some(i) => {
                self.nodes[i] = node;
                i
            }
            None => {
                self.nodes.push(node);
                self.nodes.len() - 1
            }
        };
        self.link_head(i);
        self.len += 1;
        self.bytes += item.size;
        i
    }

    /// Take node `i` out of the list.
    pub fn remove(&mut self, i: usize) -> Item {
        self.unlink(i);
        self.free.push(i);
        self.len -= 1;
        let item = self.nodes[i].item;
        self.bytes -= item.size;
        item
    }

    /// Move node `i` to the head (what LRU does on every hit).
    pub fn move_to_head(&mut self, i: usize) {
        self.unlink(i);
        self.link_head(i);
    }

    /// `(node, item)` from the newest to the oldest.
    pub fn iter(&self) -> impl Iterator<Item = (usize, Item)> + '_ {
        let mut at = self.head;
        std::iter::from_fn(move || {
            let i = some(at)?;
            at = self.nodes[i].next;
            Some((i, self.nodes[i].item))
        })
    }

    fn link_head(&mut self, i: usize) {
        self.nodes[i].prev = NIL;
        self.nodes[i].next = self.head;
        match some(self.head) {
            Some(h) => self.nodes[h].prev = i,
            None => self.tail = i,
        }
        self.head = i;
    }

    fn unlink(&mut self, i: usize) {
        let (prev, next) = (self.nodes[i].prev, self.nodes[i].next);
        match some(prev) {
            Some(p) => self.nodes[p].next = next,
            None => self.head = next,
        }
        match some(next) {
            Some(n) => self.nodes[n].prev = prev,
            None => self.tail = prev,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn keys(l: &List) -> Vec<u64> {
        l.iter().map(|(_, it)| it.key).collect()
    }

    fn item(key: u64) -> Item {
        Item::new(key, key * 10, 1)
    }

    #[test]
    fn keeps_order_and_bytes_through_moves_and_removals() {
        let mut l = List::default();
        assert!(l.is_empty() && l.tail().is_none());
        let a = l.push_head(item(1));
        let b = l.push_head(item(2));
        let c = l.push_head(item(3));
        assert_eq!((keys(&l), l.bytes(), l.len()), (vec![3, 2, 1], 60, 3));
        assert_eq!((l.tail(), l.toward_head(a)), (Some(a), Some(b)));
        l.move_to_head(a);
        assert_eq!(keys(&l), [1, 3, 2]);
        l.move_to_head(a); // already there: nothing changes
        assert_eq!(keys(&l), [1, 3, 2]);
        assert_eq!(l.remove(c).key, 3); // from the middle
        assert_eq!((keys(&l), l.bytes()), (vec![1, 2], 30));
        assert_eq!(l.toward_head(a), None);
        l.remove(b);
        l.remove(a);
        assert!(l.is_empty() && l.tail().is_none() && l.bytes() == 0);
    }

    #[test]
    fn a_reused_slot_starts_with_a_clean_counter() {
        let mut l = List::default();
        let a = l.push_head(item(1));
        l.set_refs(a, 3);
        assert_eq!(l.refs(a), 3);
        l.remove(a);
        let b = l.push_head(item(2));
        assert_eq!(a, b, "the slot is reused");
        assert_eq!(l.refs(b), 0, "the counter is not inherited");
        assert_eq!(l.item(b), item(2));
    }
}
