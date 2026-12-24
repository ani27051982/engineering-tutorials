//! S3-FIFO (Yang et al., SOSP 2023): three FIFO queues.
//!
//! * **Small** (10% of the bytes): where a new item starts.
//! * **Main** (90%): items that were read again.
//! * **Ghost**: keys only, of items that left Small. It holds keys for as
//!   many bytes of items as Main can hold.
//!
//! A hit raises the item's counter, up to 3. Nothing moves. Work happens on
//! a miss: if Small holds 10% of the cache or more, look at its tail. An
//! item read more than once since it arrived (counter above 1) moves to Main
//! with its counter cleared; any other leaves the cache and its key goes to
//! Ghost. Otherwise look at the tail of Main: a counter above 0 buys another
//! round at the head for one count, a counter of 0 means eviction. A missing
//! key that Ghost still remembers goes straight into Main.
//!
//! Two notes on following the paper. Its Algorithm 1 has the test
//! `freq > 1`, and that is what this file does. Its text says the counter is
//! cleared on the move to Main while the pseudocode leaves that out; this
//! file clears it. The paper counts objects; this file counts bytes, which
//! is the same thing when every item has size 1.
//!
//! Author: Animesh Kumar Dubey

use crate::list::List;
use crate::policy::{EvictionPolicy, Item, Queue, Touch};
use crate::rng::IdMap;

/// The largest value of an item's counter (2 bits).
pub const MAX_REFS: u8 = 3;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Place {
    Small(usize),
    Main(usize),
    Ghost(usize),
}

/// The S3-FIFO policy.
#[derive(Debug, Default)]
pub struct S3Fifo {
    capacity: u64,
    small: List,
    main: List,
    ghost: List,
    index: IdMap<u64, Place>,
    steps: u64,
}

impl S3Fifo {
    /// An S3-FIFO cache of `capacity` bytes.
    pub fn new(capacity: u64) -> Self {
        S3Fifo {
            capacity,
            ..S3Fifo::default()
        }
    }

    fn main_capacity(&self) -> u64 {
        self.capacity - self.capacity / 10
    }

    fn evict(&mut self, out: &mut Vec<Item>) {
        // Main can be empty while Small is under its share: one item of
        // more than 90% of the cache needs room. Then Small must give way.
        if self.small.bytes() * 10 >= self.capacity || self.main.is_empty() {
            self.evict_small(out);
        } else {
            self.evict_main(out);
        }
    }

    /// Move re-read items to Main until one item is found that has to go.
    fn evict_small(&mut self, out: &mut Vec<Item>) {
        while let Some(t) = self.small.tail() {
            let refs = self.small.refs(t);
            let item = self.small.remove(t);
            if refs <= 1 {
                self.remember(item);
                out.push(item);
                return;
            }
            self.steps += 1;
            self.push_main(item);
            while self.main.bytes() > self.main_capacity() {
                self.evict_main(out);
            }
        }
    }

    /// Reinsert re-read items at the head until one with counter 0 is found.
    fn evict_main(&mut self, out: &mut Vec<Item>) {
        while let Some(t) = self.main.tail() {
            let refs = self.main.refs(t);
            if refs == 0 {
                let item = self.main.remove(t);
                self.index.remove(&item.key);
                out.push(item);
                return;
            }
            self.steps += 1;
            self.main.move_to_head(t);
            self.main.set_refs(t, refs - 1);
        }
    }

    fn push_main(&mut self, item: Item) {
        let i = self.main.push_head(item);
        self.index.insert(item.key, Place::Main(i));
    }

    fn remember(&mut self, item: Item) {
        let i = self.ghost.push_head(item);
        self.index.insert(item.key, Place::Ghost(i));
        while self.ghost.bytes() > self.main_capacity() {
            let oldest = self.ghost.tail().expect("ghost bytes without a ghost");
            let forgotten = self.ghost.remove(oldest);
            self.index.remove(&forgotten.key);
        }
    }

    /// Keys in the ghost queue.
    pub fn ghosts(&self) -> usize {
        self.ghost.len()
    }
}

impl EvictionPolicy for S3Fifo {
    fn name(&self) -> &'static str {
        "s3-fifo"
    }
    fn capacity(&self) -> u64 {
        self.capacity
    }
    fn used(&self) -> u64 {
        self.small.bytes() + self.main.bytes()
    }
    fn len(&self) -> usize {
        self.small.len() + self.main.len()
    }

    fn touch(&self, key: u64) -> Touch {
        let (queue, i) = match self.index.get(&key) {
            Some(&Place::Small(i)) => (&self.small, i),
            Some(&Place::Main(i)) => (&self.main, i),
            _ => return Touch::Miss,
        };
        let refs = queue.refs(i);
        let wrote = refs < MAX_REFS;
        if wrote {
            queue.set_refs(i, refs + 1);
        }
        Touch::Shared { wrote }
    }

    fn insert(&mut self, item: Item) -> Vec<Item> {
        if item.size > self.capacity {
            return vec![item];
        }
        // Look in Ghost before evicting: the eviction may push this very
        // key out of Ghost.
        let returning = match self.index.get(&item.key) {
            Some(&Place::Ghost(i)) => {
                self.ghost.remove(i);
                self.index.remove(&item.key);
                true
            }
            _ => false,
        };
        let mut out = Vec::new();
        while self.used() + item.size > self.capacity {
            self.evict(&mut out);
        }
        if returning {
            self.push_main(item);
        } else {
            let i = self.small.push_head(item);
            self.index.insert(item.key, Place::Small(i));
        }
        out
    }

    fn remove(&mut self, key: u64) -> bool {
        match self.index.get(&key) {
            Some(&Place::Small(i)) => self.small.remove(i),
            Some(&Place::Main(i)) => self.main.remove(i),
            // A ghost holds no data to drop, and the key is still popular.
            _ => return false,
        };
        self.index.remove(&key);
        true
    }

    fn search_steps(&self) -> u64 {
        self.steps
    }

    fn queues(&self) -> Vec<Queue> {
        let list = |name, l: &List| Queue {
            name,
            items: l.iter().map(|(i, it)| (it.key, l.refs(i))).collect(),
        };
        vec![
            list("small", &self.small),
            list("main", &self.main),
            list("ghost", &self.ghost),
        ]
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn one(key: u64) -> Item {
        Item::new(key, 1, 1)
    }

    fn keys(c: &S3Fifo, queue: usize) -> Vec<u64> {
        c.queues()[queue].items.iter().map(|&(k, _)| k).collect()
    }

    #[test]
    fn the_counter_stops_at_three_and_then_stops_writing() {
        let mut c = S3Fifo::new(10);
        c.insert(one(1));
        for wrote in [true, true, true, false, false] {
            assert_eq!(c.touch(1), Touch::Shared { wrote });
        }
        assert_eq!(c.queues()[0].items, [(1, 3)]);
    }

    #[test]
    fn two_reads_after_arrival_promote_and_one_does_not() {
        let mut c = S3Fifo::new(4);
        for k in 1..=4 {
            c.insert(one(k));
        }
        c.touch(1);
        c.touch(2);
        c.touch(2);
        // 1 was read once after it arrived: it leaves, its key is kept.
        assert_eq!(c.insert(one(5)), [one(1)]);
        assert_eq!(keys(&c, 2), [1]);
        // 2 was read twice: it moves to Main with a clean counter, 3 leaves.
        assert_eq!(c.insert(one(6)), [one(3)]);
        assert_eq!(c.queues()[1].items, [(2, 0)]);
        assert_eq!(keys(&c, 0), [6, 5, 4]);
        assert_eq!((c.ghosts(), c.search_steps()), (2, 1));
    }

    #[test]
    fn a_key_the_ghost_remembers_returns_into_main() {
        let mut c = S3Fifo::new(3);
        for k in 1..=4 {
            c.insert(one(k));
        }
        assert_eq!((c.touch(1), keys(&c, 2)), (Touch::Miss, vec![1]));
        assert_eq!(c.insert(one(1)), [one(2)]);
        assert_eq!((keys(&c, 1), keys(&c, 2)), (vec![1], vec![2]));
        // A ghost holds no data, so there is nothing to remove.
        assert!(!c.remove(2));
        assert_eq!(c.ghosts(), 1);
    }

    #[test]
    fn main_gives_another_round_for_each_count() {
        let mut c = S3Fifo::new(2);
        for k in [1, 2, 3, 1, 4, 2] {
            c.insert(one(k)); // 1 and 2 return through Ghost into Main
        }
        assert_eq!((keys(&c, 1), c.len()), (vec![2, 1], 2));
        c.touch(1);
        // Small is empty: the tail of Main is 1, but its count buys a round.
        assert_eq!(c.insert(one(9)), [one(2)]);
        assert_eq!(c.queues()[1].items, [(1, 0)]);
    }

    #[test]
    fn the_ghost_queue_is_bounded_by_the_bytes_main_can_hold() {
        let mut c = S3Fifo::new(100);
        for k in 0..10_000 {
            c.insert(one(k));
        }
        assert_eq!((c.ghosts(), c.len()), (90, 100));
        assert_eq!(c.index.len(), 190, "nothing else is remembered");
    }
}
