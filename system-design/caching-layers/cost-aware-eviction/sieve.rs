//! SIEVE (Zhang et al., NSDI 2024): one FIFO queue, one visited bit per
//! item and a hand.
//!
//! * A hit sets the bit. Nothing moves.
//! * On a miss with a full cache the hand walks from where it stopped
//!   towards the head. It clears set bits and passes on; the first item with
//!   a clear bit is evicted and the hand stays at its newer neighbour. Past
//!   the head it wraps to the tail.
//! * The new item goes in at the head with a clear bit.
//!
//! The difference from CLOCK is that a survivor keeps its place instead of
//! moving to the head. Old survivors collect behind the hand, and the hand
//! spends its time among the new items, which is what removes keys read only
//! once quickly.
//!
//! The paper ignores sizes in its main comparison. Here an insert evicts
//! until the new item fits, one hand walk per victim.
//!
//! Author: Animesh Kumar Dubey

use crate::list::List;
use crate::policy::{EvictionPolicy, Item, Queue, Touch};
use crate::rng::IdMap;

/// The SIEVE policy.
#[derive(Debug, Default)]
pub struct Sieve {
    capacity: u64,
    queue: List,
    index: IdMap<u64, usize>,
    /// Where the next search starts; `None` means at the tail.
    hand: Option<usize>,
    steps: u64,
}

impl Sieve {
    /// A SIEVE cache of `capacity` bytes.
    pub fn new(capacity: u64) -> Self {
        Sieve {
            capacity,
            ..Sieve::default()
        }
    }

    fn evict(&mut self) -> Item {
        let tail = self.queue.tail().expect("a full cache holds an item");
        let mut at = self.hand.unwrap_or(tail);
        // Terminates: one full turn clears every bit.
        while self.queue.refs(at) == 1 {
            self.queue.set_refs(at, 0);
            self.steps += 1;
            at = self.queue.toward_head(at).unwrap_or(tail);
        }
        // Read the neighbour before the node leaves the list.
        self.hand = self.queue.toward_head(at);
        let item = self.queue.remove(at);
        self.index.remove(&item.key);
        item
    }
}

impl EvictionPolicy for Sieve {
    fn name(&self) -> &'static str {
        "sieve"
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
        let Some(&i) = self.index.get(&key) else {
            return Touch::Miss;
        };
        // Writing only when the bit changes keeps the cache line of a hot
        // item shared between cores.
        let wrote = self.queue.refs(i) == 0;
        if wrote {
            self.queue.set_refs(i, 1);
        }
        Touch::Shared { wrote }
    }

    fn insert(&mut self, item: Item) -> Vec<Item> {
        if item.size > self.capacity {
            return vec![item];
        }
        let mut out = Vec::new();
        while self.used() + item.size > self.capacity {
            out.push(self.evict());
        }
        self.index.insert(item.key, self.queue.push_head(item));
        out
    }

    fn remove(&mut self, key: u64) -> bool {
        let Some(i) = self.index.remove(&key) else {
            return false;
        };
        // A hand left on a removed node would later follow a reused slot.
        if self.hand == Some(i) {
            self.hand = self.queue.toward_head(i);
        }
        self.queue.remove(i);
        true
    }

    fn search_steps(&self) -> u64 {
        self.steps
    }

    fn queues(&self) -> Vec<Queue> {
        let q = &self.queue;
        let items = q.iter().map(|(i, it)| (it.key, q.refs(i))).collect();
        vec![Queue {
            name: "queue",
            items,
        }]
    }

    fn hand(&self) -> Option<u64> {
        self.hand.map(|i| self.queue.item(i).key)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn one(key: u64) -> Item {
        Item::new(key, 1, 1)
    }

    fn filled(n: u64) -> Sieve {
        let mut c = Sieve::new(n);
        for k in 1..=n {
            assert!(c.insert(one(k)).is_empty());
        }
        c
    }

    #[test]
    fn a_hit_writes_the_bit_once_and_moves_nothing() {
        let c = filled(3);
        assert_eq!(c.touch(1), Touch::Shared { wrote: true });
        assert_eq!(c.touch(1), Touch::Shared { wrote: false });
        assert_eq!(c.touch(9), Touch::Miss);
        assert_eq!(c.queues()[0].items, [(3, 0), (2, 0), (1, 1)]);
    }

    #[test]
    fn survivors_stay_in_place_and_the_hand_moves_on() {
        let mut c = filled(4);
        c.touch(1);
        c.touch(3);
        // The hand clears 1, evicts 2 and rests on 3.
        assert_eq!(c.insert(one(5)), [one(2)]);
        assert_eq!(c.queues()[0].items, [(5, 0), (4, 0), (3, 1), (1, 0)]);
        assert_eq!((c.hand(), c.search_steps()), (Some(3), 1));
        // From 3 (cleared) to 4, which goes.
        assert_eq!(c.insert(one(6)), [one(4)]);
        assert_eq!(c.hand(), Some(5));
    }

    #[test]
    fn the_hand_wraps_from_the_head_to_the_tail() {
        let mut c = filled(3);
        for k in 1..=3 {
            c.touch(k);
        }
        // Every bit is set: one full turn clears them, then the tail goes.
        assert_eq!(c.insert(one(4)), [one(1)]);
        assert_eq!((c.hand(), c.search_steps()), (Some(2), 3));
        // Evicting the head leaves no newer neighbour: start at the tail.
        let mut c = filled(2);
        c.touch(1);
        assert_eq!(c.insert(one(3)), [one(2)]);
        assert_eq!(c.hand(), None);
        assert_eq!(c.insert(one(4)), [one(1)]);
    }
}
