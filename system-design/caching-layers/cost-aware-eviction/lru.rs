//! LRU, the baseline: every hit moves the item to the head of one queue.
//!
//! The move is why a plain LRU needs an exclusive lock on every hit, and why
//! one scan flushes it: a key read once enters at the head, ahead of every
//! key that has been useful for hours.
//!
//! Author: Animesh Kumar Dubey

use crate::list::List;
use crate::policy::{EvictionPolicy, Item, Queue, Touch};
use crate::rng::IdMap;

/// Least recently used.
#[derive(Debug, Default)]
pub struct Lru {
    capacity: u64,
    queue: List,
    index: IdMap<u64, usize>,
}

impl Lru {
    /// An LRU cache of `capacity` bytes.
    pub fn new(capacity: u64) -> Self {
        Lru {
            capacity,
            ..Lru::default()
        }
    }
}

impl EvictionPolicy for Lru {
    fn name(&self) -> &'static str {
        "lru"
    }
    fn capacity(&self) -> u64 {
        self.capacity
    }
    fn used(&self) -> u64 {
        self.queue.bytes()
    }
    fn len(&self) -> usize {
        self.queue.len()
    }

    fn touch(&self, key: u64) -> Touch {
        if self.index.contains_key(&key) {
            Touch::Exclusive
        } else {
            Touch::Miss
        }
    }

    fn hit(&mut self, key: u64) {
        if let Some(&i) = self.index.get(&key) {
            self.queue.move_to_head(i);
        }
    }

    fn insert(&mut self, item: Item) -> Vec<Item> {
        if item.size > self.capacity {
            return vec![item];
        }
        let mut out = Vec::new();
        while self.used() + item.size > self.capacity {
            let oldest = self.queue.tail().expect("a full cache holds an item");
            let gone = self.queue.remove(oldest);
            self.index.remove(&gone.key);
            out.push(gone);
        }
        self.index.insert(item.key, self.queue.push_head(item));
        out
    }

    fn remove(&mut self, key: u64) -> bool {
        let found = self.index.remove(&key);
        found.map(|i| self.queue.remove(i)).is_some()
    }

    fn queues(&self) -> Vec<Queue> {
        let items = self.queue.iter().map(|(_, it)| (it.key, 0)).collect();
        vec![Queue {
            name: "queue",
            items,
        }]
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn evicts_the_least_recently_read_item() {
        let mut c = Lru::new(3);
        for k in 1..=3 {
            assert!(c.insert(Item::new(k, 1, 1)).is_empty());
        }
        assert_eq!(c.touch(1), Touch::Exclusive);
        c.hit(1);
        assert_eq!(c.insert(Item::new(4, 1, 1)), [Item::new(2, 1, 1)]);
        assert_eq!(c.queues()[0].items, [(4, 0), (1, 0), (3, 0)]);
        // A large item pushes out as many as it needs.
        assert_eq!(c.insert(Item::new(5, 2, 1)).len(), 2);
        assert_eq!(c.queues()[0].items, [(5, 0), (4, 0)]);
    }
}
