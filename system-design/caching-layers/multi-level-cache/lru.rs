//! A least-recently-used list with O(1) get, insert, touch and eviction.
//!
//! Every cache in this lesson is built from it: the L1 near cache uses one
//! (plain LRU), two (segmented LRU: probation and protected) or three
//! (W-TinyLFU: a small window in front of a segmented main area); each L2
//! node uses one; the stack-distance code in [`crate::mattson`] checks its
//! curve against it.
//!
//! The entries live in a slab (`Vec`) and are chained by index into a
//! doubly linked list, most recently used at the head; a map from key to
//! slot finds them. No allocation per operation once the slab has grown.
//!
//! Author: Animesh Kumar Dubey

use crate::rng::IdMap;

const NIL: usize = usize::MAX;

#[derive(Debug, Clone)]
struct Node<V> {
    key: u64,
    val: Option<V>,
    prev: usize,
    next: usize,
}

/// An LRU list of `u64` keys to values of type `V`, holding at most
/// `capacity` entries (`usize::MAX` for "never evict on insert").
#[derive(Debug, Clone)]
pub struct Lru<V> {
    map: IdMap<u64, usize>,
    nodes: Vec<Node<V>>,
    free: Vec<usize>,
    head: usize, // most recently used
    tail: usize, // least recently used
    cap: usize,
}

impl<V> Lru<V> {
    /// An empty list that evicts once it holds more than `capacity` entries.
    pub fn new(capacity: usize) -> Self {
        Lru {
            map: IdMap::default(),
            nodes: Vec::new(),
            free: Vec::new(),
            head: NIL,
            tail: NIL,
            cap: capacity,
        }
    }

    /// Entries held.
    pub fn len(&self) -> usize {
        self.map.len()
    }

    /// True when empty.
    pub fn is_empty(&self) -> bool {
        self.map.is_empty()
    }

    /// The capacity.
    pub fn capacity(&self) -> usize {
        self.cap
    }

    /// Change the capacity (entries over it are evicted at the next insert).
    pub fn set_capacity(&mut self, cap: usize) {
        self.cap = cap;
    }

    /// True if `key` is held.
    pub fn contains(&self, key: u64) -> bool {
        self.map.contains_key(&key)
    }

    fn unlink(&mut self, i: usize) {
        let (p, n) = (self.nodes[i].prev, self.nodes[i].next);
        if p == NIL {
            self.head = n;
        } else {
            self.nodes[p].next = n;
        }
        if n == NIL {
            self.tail = p;
        } else {
            self.nodes[n].prev = p;
        }
    }

    fn push_front(&mut self, i: usize) {
        self.nodes[i].prev = NIL;
        self.nodes[i].next = self.head;
        if self.head != NIL {
            self.nodes[self.head].prev = i;
        }
        self.head = i;
        if self.tail == NIL {
            self.tail = i;
        }
    }

    /// The value for `key`, marking it most recently used.
    pub fn get(&mut self, key: u64) -> Option<&mut V> {
        let i = *self.map.get(&key)?;
        if self.head != i {
            self.unlink(i);
            self.push_front(i);
        }
        self.nodes[i].val.as_mut()
    }

    /// The value for `key` without changing the order.
    pub fn peek(&self, key: u64) -> Option<&V> {
        let i = *self.map.get(&key)?;
        self.nodes[i].val.as_ref()
    }

    /// Mutable access without changing the order.
    pub fn peek_mut(&mut self, key: u64) -> Option<&mut V> {
        let i = *self.map.get(&key)?;
        self.nodes[i].val.as_mut()
    }

    /// Insert or replace `key` as most recently used. Returns the entry
    /// evicted to stay within the capacity, if any (the least recently used
    /// one; that is the key just inserted only when the capacity is 0).
    pub fn insert(&mut self, key: u64, val: V) -> Option<(u64, V)> {
        if let Some(&i) = self.map.get(&key) {
            self.nodes[i].val = Some(val);
            if self.head != i {
                self.unlink(i);
                self.push_front(i);
            }
            return None;
        }
        let node = Node {
            key,
            val: Some(val),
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
        self.map.insert(key, i);
        self.push_front(i);
        if self.map.len() > self.cap {
            self.pop_lru()
        } else {
            None
        }
    }

    /// Remove `key`.
    pub fn remove(&mut self, key: u64) -> Option<V> {
        let i = self.map.remove(&key)?;
        self.unlink(i);
        self.free.push(i);
        self.nodes[i].val.take()
    }

    /// The least recently used key.
    pub fn lru_key(&self) -> Option<u64> {
        (self.tail != NIL).then(|| self.nodes[self.tail].key)
    }

    /// Remove and return the least recently used entry.
    pub fn pop_lru(&mut self) -> Option<(u64, V)> {
        let key = self.lru_key()?;
        let v = self.remove(key)?;
        Some((key, v))
    }

    /// Keys from most to least recently used (for tests and examples).
    pub fn keys(&self) -> Vec<u64> {
        let mut out = Vec::with_capacity(self.len());
        let mut i = self.head;
        while i != NIL {
            out.push(self.nodes[i].key);
            i = self.nodes[i].next;
        }
        out
    }

    /// Drop everything.
    pub fn clear(&mut self) {
        self.map.clear();
        self.nodes.clear();
        self.free.clear();
        self.head = NIL;
        self.tail = NIL;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn evicts_the_least_recently_used() {
        let mut l = Lru::new(3);
        for k in 1..=3 {
            assert!(l.insert(k, k * 10).is_none());
        }
        assert_eq!(l.get(1), Some(&mut 10)); // 1 is now most recent
        assert_eq!(l.insert(4, 40), Some((2, 20)));
        assert_eq!(l.keys(), vec![4, 1, 3]);
        assert_eq!(l.peek(3), Some(&30));
        assert_eq!(l.keys(), vec![4, 1, 3], "peek does not reorder");
        assert_eq!(l.insert(1, 11), None, "replace keeps the size");
        assert_eq!(l.keys(), vec![1, 4, 3]);
        assert_eq!(l.remove(4), Some(40));
        assert_eq!(l.pop_lru(), Some((3, 30)));
        assert_eq!((l.len(), l.lru_key()), (1, Some(1)));
        assert_eq!(l.pop_lru(), Some((1, 11)));
        assert!(l.is_empty() && l.pop_lru().is_none());
    }

    #[test]
    fn slots_are_reused_and_the_list_stays_consistent() {
        let mut l = Lru::new(100);
        for round in 0..10u64 {
            for k in 0..100 {
                l.insert(k + round * 1000, k);
            }
        }
        assert_eq!(l.len(), 100);
        assert!(l.nodes.len() <= 101, "slab reused: {}", l.nodes.len());
        let keys = l.keys();
        assert_eq!(keys.len(), 100);
        assert_eq!(keys[0], 9099);
        assert_eq!(*keys.last().unwrap(), 9000);
        l.set_capacity(10);
        l.insert(1, 1);
        // Only one entry is evicted per insert; shrinking is lazy.
        assert_eq!(l.len(), 100);
        l.clear();
        assert!(l.is_empty() && l.keys().is_empty());
    }
}
