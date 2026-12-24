//! W-TinyLFU, the frequency-based reference point.
//!
//! A 1% LRU window takes new items. What falls out of the window has to beat
//! the main area's next victim on recent read count, estimated by a small
//! count-min sketch, or it is dropped. The main area is a segmented LRU (20%
//! probation, 80% protected).
//!
//! The [multi-level cache](../multi-level-cache/) and
//! [caching](../../caching/) lessons explain it; it is here to compare with,
//! with one change: budgets are in bytes. A large candidate therefore meets
//! several victims in turn and must be read more often than each of them.
//! Those it beat before it lost are gone all the same.
//!
//! Author: Animesh Kumar Dubey

use crate::list::List;
use crate::policy::{EvictionPolicy, Item, Queue, Touch};
use crate::rng::{mix, IdMap};

const ROWS: usize = 4;
const MAX_COUNT: u8 = 15;

/// A count-min sketch with aging: "how often was this key read lately?".
#[derive(Debug)]
struct Sketch {
    mask: u64,
    counters: Vec<u8>,
    additions: usize,
    sample: usize,
}

impl Sketch {
    fn new(expected_items: usize) -> Self {
        let width = (4 * expected_items).next_power_of_two().max(64);
        Sketch {
            mask: width as u64 - 1,
            counters: vec![0; ROWS * width],
            additions: 0,
            sample: 10 * expected_items.max(1),
        }
    }

    fn slots(&self, key: u64) -> [usize; ROWS] {
        let width = self.mask as usize + 1;
        std::array::from_fn(|r| r * width + (mix(key ^ mix(r as u64 + 1)) & self.mask) as usize)
    }

    fn estimate(&self, key: u64) -> u8 {
        let counts = self.slots(key).map(|s| self.counters[s]);
        counts.into_iter().fold(MAX_COUNT, u8::min)
    }

    fn record(&mut self, key: u64) {
        let low = self.estimate(key);
        // Raise only the lowest counters: the others are already too high
        // because of collisions.
        for s in self.slots(key) {
            if self.counters[s] == low && low < MAX_COUNT {
                self.counters[s] += 1;
            }
        }
        self.additions += 1;
        if self.additions >= self.sample {
            // Halve everything, or yesterday's favourites block today's.
            self.counters.iter_mut().for_each(|c| *c /= 2);
            self.additions /= 2;
        }
    }
}

#[derive(Debug, Clone, Copy)]
enum Place {
    Window(usize),
    Probation(usize),
    Protected(usize),
}

/// The W-TinyLFU policy.
#[derive(Debug)]
pub struct WTinyLfu {
    capacity: u64,
    window: List,
    probation: List,
    protected: List,
    index: IdMap<u64, Place>,
    sketch: Sketch,
}

impl WTinyLfu {
    /// A W-TinyLFU cache of `capacity` bytes for about `expected_items`.
    pub fn new(capacity: u64, expected_items: usize) -> Self {
        WTinyLfu {
            capacity,
            window: List::default(),
            probation: List::default(),
            protected: List::default(),
            index: IdMap::default(),
            sketch: Sketch::new(expected_items),
        }
    }

    fn window_capacity(&self) -> u64 {
        self.capacity / 100
    }

    fn main_capacity(&self) -> u64 {
        self.capacity - self.window_capacity()
    }

    /// Let `candidate` into the main area if it is read more often than
    /// everything that must leave for it.
    fn admit(&mut self, candidate: Item, out: &mut Vec<Item>) {
        let reads = self.sketch.estimate(candidate.key);
        while self.probation.bytes() + self.protected.bytes() + candidate.size
            > self.main_capacity()
        {
            let (list, tail) = match self.probation.tail() {
                Some(t) => (&mut self.probation, Some(t)),
                None => {
                    let t = self.protected.tail();
                    (&mut self.protected, t)
                }
            };
            // No victim left means the candidate alone exceeds the main area.
            let beaten = tail.filter(|&t| reads > self.sketch.estimate(list.item(t).key));
            let Some(victim) = beaten else {
                self.index.remove(&candidate.key);
                out.push(candidate);
                return;
            };
            let gone = list.remove(victim);
            self.index.remove(&gone.key);
            out.push(gone);
        }
        let i = self.probation.push_head(candidate);
        self.index.insert(candidate.key, Place::Probation(i));
    }
}

impl EvictionPolicy for WTinyLfu {
    fn name(&self) -> &'static str {
        "w-tinylfu"
    }
    fn capacity(&self) -> u64 {
        self.capacity
    }
    fn used(&self) -> u64 {
        self.window.bytes() + self.probation.bytes() + self.protected.bytes()
    }
    fn len(&self) -> usize {
        self.index.len()
    }

    fn touch(&self, key: u64) -> Touch {
        if self.index.contains_key(&key) {
            Touch::Exclusive
        } else {
            Touch::Miss
        }
    }

    fn hit(&mut self, key: u64) {
        let Some(&place) = self.index.get(&key) else {
            return;
        };
        self.sketch.record(key);
        match place {
            Place::Window(i) => self.window.move_to_head(i),
            Place::Protected(i) => self.protected.move_to_head(i),
            Place::Probation(i) => {
                let item = self.probation.remove(i);
                let i = self.protected.push_head(item);
                self.index.insert(key, Place::Protected(i));
                while self.protected.bytes() > self.main_capacity() / 5 * 4 {
                    let t = self
                        .protected
                        .tail()
                        .expect("protected bytes without items");
                    let demoted = self.protected.remove(t);
                    let i = self.probation.push_head(demoted);
                    self.index.insert(demoted.key, Place::Probation(i));
                }
            }
        }
    }

    fn insert(&mut self, item: Item) -> Vec<Item> {
        if item.size > self.capacity {
            return vec![item];
        }
        self.sketch.record(item.key);
        let mut out = Vec::new();
        let i = self.window.push_head(item);
        self.index.insert(item.key, Place::Window(i));
        while self.window.bytes() > self.window_capacity() {
            let t = self.window.tail().expect("window bytes without items");
            let candidate = self.window.remove(t);
            self.admit(candidate, &mut out);
        }
        out
    }

    fn remove(&mut self, key: u64) -> bool {
        match self.index.remove(&key) {
            Some(Place::Window(i)) => self.window.remove(i),
            Some(Place::Probation(i)) => self.probation.remove(i),
            Some(Place::Protected(i)) => self.protected.remove(i),
            None => return false,
        };
        true
    }

    fn queues(&self) -> Vec<Queue> {
        let list = |name, l: &List| Queue {
            name,
            items: l
                .iter()
                .map(|(_, it)| (it.key, self.sketch.estimate(it.key)))
                .collect(),
        };
        vec![
            list("window", &self.window),
            list("probation", &self.probation),
            list("protected", &self.protected),
        ]
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn one(key: u64) -> Item {
        Item::new(key, 1, 1)
    }

    #[test]
    fn the_sketch_counts_saturates_and_ages() {
        let mut s = Sketch::new(100);
        for _ in 0..5 {
            s.record(42);
        }
        assert_eq!((s.estimate(42), s.estimate(7)), (5, 0));
        for _ in 0..100 {
            s.record(42);
        }
        assert_eq!(s.estimate(42), 15);
        for k in 1_000..1_895 {
            s.record(k); // the 1,000th addition halves every counter
        }
        assert_eq!((s.estimate(42), s.additions), (7, 500));
    }

    #[test]
    fn a_newcomer_must_beat_the_victim() {
        let mut c = WTinyLfu::new(100, 100);
        for k in 0..100 {
            assert!(c.insert(one(k)).is_empty());
        }
        for k in 0..100 {
            c.hit(k);
        }
        // Read once against victims read twice: it leaves as soon as the
        // next item pushes it out of the one-item window.
        c.insert(one(500));
        assert_eq!(c.insert(one(501)), [one(500)]);
        // 600 comes back until its count is higher than the victim's.
        for _ in 0..3 {
            c.insert(one(600));
            c.insert(one(601));
        }
        assert_ne!(c.touch(600), Touch::Miss);
        assert_eq!((c.len(), c.used()), (100, 100));
    }

    #[test]
    fn hits_promote_and_the_protected_area_is_bounded() {
        let mut c = WTinyLfu::new(100, 100);
        for k in 0..100 {
            c.insert(one(k));
        }
        for k in 0..100 {
            c.hit(k);
            c.hit(k);
        }
        let sizes: Vec<usize> = c.queues().iter().map(|q| q.items.len()).collect();
        assert_eq!(sizes, [1, 23, 76], "window, probation, protected");
        // With probation empty the victim comes from the protected area.
        let mut c = WTinyLfu::new(100, 10);
        c.insert(Item::new(1, 70, 1));
        c.hit(1);
        assert_eq!(c.queues()[2].items.len(), 1);
        for _ in 0..3 {
            c.insert(Item::new(2, 60, 1));
        }
        assert_eq!(c.touch(1), Touch::Miss, "2 was read more often");
        assert_eq!(c.touch(2), Touch::Exclusive);
    }

    #[test]
    fn an_item_too_big_for_the_main_area_is_dropped() {
        let mut c = WTinyLfu::new(1_000, 10);
        let big = Item::new(1, 995, 1);
        assert_eq!(c.insert(big), [big]);
        assert!(c.is_empty());
    }
}
