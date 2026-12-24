//! GDSF, Greedy-Dual-Size-Frequency (Cherkasova, HP Labs report HPL-98-69,
//! 1998), the policy that knows what a miss costs and what an item weighs.
//!
//! ```text
//! priority = L + reads x cost / size
//! ```
//!
//! The item with the lowest priority leaves first. `reads` counts from the
//! moment the item was cached. `L` (the report calls it Clock) is the
//! **inflation value**: it starts at 0 and rises to the priority of each
//! victim. An item gets the current `L` when it is cached and again on every
//! hit, so an item that is no longer read keeps an old, low `L` and in time
//! falls below everything new. Without `L`, an item read a thousand times
//! last month outranks today's items for ever ([`Aging::Off`]).
//!
//! `cost` decides what the cache optimises ([`CostModel`]).
//!
//! **One change from the report.** If the new item itself has one of the
//! lowest priorities, the report does not cache it, evicts nothing and leaves
//! the clock alone. Taken literally ([`Aging::EvictionsOnly`]) this can
//! freeze a cache: once every cached item outranks a newcomer, nothing is
//! evicted, so `L` stops, so no newcomer ever gets in. Here a refusal also
//! raises `L`, to the priority of the refused item, as if it had been cached
//! and evicted at once ([`Aging::Full`]).
//!
//! Author: Animesh Kumar Dubey

use crate::policy::{EvictionPolicy, Item, Queue, Touch};
use crate::rng::IdMap;
use std::collections::BTreeSet;

/// What counts as the cost of a miss.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CostModel {
    /// The item's rebuild time: saves the most database time.
    DbTime,
    /// The same cost for every item: the most object hits.
    Uniform,
    /// `2 + size / 536`, the report's estimate of network packets: closer to
    /// the most byte hits.
    Packets,
}

/// When the inflation value rises.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Aging {
    /// On every eviction and every refusal (what this lesson uses).
    Full,
    /// On evictions only, as the report is written. Can freeze.
    EvictionsOnly,
    /// Never: the stale-favourite bug.
    Off,
}

#[derive(Debug, Clone, Copy)]
struct Entry {
    item: Item,
    reads: u64,
    rank: Rank,
}

/// `(priority bits, access number, key)`. The bits of non-negative floats
/// sort like the floats; the access number breaks ties, oldest first.
type Rank = (u64, u64, u64);

/// The GDSF policy.
#[derive(Debug)]
pub struct Gdsf {
    capacity: u64,
    used: u64,
    cost: CostModel,
    aging: Aging,
    inflation: f64,
    accesses: u64,
    entries: IdMap<u64, Entry>,
    order: BTreeSet<Rank>,
}

impl Gdsf {
    /// A GDSF cache of `capacity` bytes.
    pub fn new(capacity: u64, cost: CostModel, aging: Aging) -> Self {
        Gdsf {
            capacity,
            used: 0,
            cost,
            aging,
            inflation: 0.0,
            accesses: 0,
            entries: IdMap::default(),
            order: BTreeSet::new(),
        }
    }

    /// The inflation value `L`.
    pub fn inflation(&self) -> f64 {
        self.inflation
    }

    /// The priority of a cached key.
    pub fn priority(&self, key: u64) -> Option<f64> {
        self.entries.get(&key).map(|e| f64::from_bits(e.rank.0))
    }

    /// The rank of an item read `reads` times, accessed now.
    fn rank(&mut self, item: &Item, reads: u64) -> Rank {
        let cost = match self.cost {
            CostModel::DbTime => item.cost_us as f64,
            CostModel::Uniform => 1.0,
            CostModel::Packets => 2.0 + item.size as f64 / 536.0,
        };
        let priority = self.inflation + reads as f64 * cost / item.size.max(1) as f64;
        self.accesses += 1;
        (priority.to_bits(), self.accesses, item.key)
    }

    fn drop_entry(&mut self, key: u64) -> Option<Item> {
        let e = self.entries.remove(&key)?;
        self.order.remove(&e.rank);
        self.used -= e.item.size;
        Some(e.item)
    }
}

impl EvictionPolicy for Gdsf {
    fn name(&self) -> &'static str {
        "gdsf"
    }
    fn capacity(&self) -> u64 {
        self.capacity
    }
    fn used(&self) -> u64 {
        self.used
    }
    fn len(&self) -> usize {
        self.entries.len()
    }

    fn touch(&self, key: u64) -> Touch {
        if self.entries.contains_key(&key) {
            Touch::Exclusive
        } else {
            Touch::Miss
        }
    }

    fn hit(&mut self, key: u64) {
        let Some(mut e) = self.entries.get(&key).copied() else {
            return;
        };
        self.order.remove(&e.rank);
        e.reads += 1;
        e.rank = self.rank(&e.item, e.reads);
        self.order.insert(e.rank);
        self.entries.insert(key, e);
    }

    fn insert(&mut self, item: Item) -> Vec<Item> {
        if item.size > self.capacity {
            return vec![item];
        }
        let rank = self.rank(&item, 1);
        // Pick the victims before touching anything: if the newcomer is
        // among the lowest, nothing may be evicted for it.
        let mut room = self.capacity - self.used;
        let mut victims: Vec<Rank> = Vec::new();
        for &r in &self.order {
            if room >= item.size {
                break;
            }
            if r > rank {
                if self.aging == Aging::Full {
                    self.inflation = f64::from_bits(rank.0);
                }
                return vec![item];
            }
            room += self.entries[&r.2].item.size;
            victims.push(r);
        }
        if let (Some(last), true) = (victims.last(), self.aging != Aging::Off) {
            self.inflation = f64::from_bits(last.0);
        }
        let out = victims
            .iter()
            .filter_map(|r| self.drop_entry(r.2))
            .collect();
        self.used += item.size;
        self.order.insert(rank);
        let reads = 1;
        self.entries.insert(item.key, Entry { item, reads, rank });
        out
    }

    fn remove(&mut self, key: u64) -> bool {
        self.drop_entry(key).is_some()
    }

    fn queues(&self) -> Vec<Queue> {
        let reads = |k: u64| self.entries[&k].reads.min(255) as u8;
        // Highest priority first, so the next victim is last as in a queue.
        let items = self.order.iter().rev().map(|r| (r.2, reads(r.2))).collect();
        vec![Queue {
            name: "by priority",
            items,
        }]
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn gdsf(capacity: u64) -> Gdsf {
        Gdsf::new(capacity, CostModel::DbTime, Aging::Full)
    }

    #[test]
    fn priority_is_reads_times_cost_over_size() {
        let mut c = gdsf(100);
        c.insert(Item::new(1, 10, 50));
        c.insert(Item::new(2, 20, 50));
        assert_eq!((c.priority(1), c.priority(2)), (Some(5.0), Some(2.5)));
        c.hit(2);
        c.hit(2);
        assert_eq!((c.priority(2), c.priority(3)), (Some(7.5), None));
        assert_eq!(c.queues()[0].items, [(2, 3), (1, 1)]);
        let mut p = Gdsf::new(10_000, CostModel::Packets, Aging::Full);
        p.insert(Item::new(1, 5_360, 9));
        assert_eq!(p.priority(1), Some(12.0 / 5_360.0));
        let mut u = Gdsf::new(100, CostModel::Uniform, Aging::Full);
        u.insert(Item::new(1, 4, 9));
        assert_eq!(u.priority(1), Some(0.25));
    }

    #[test]
    fn a_victim_raises_the_inflation_value() {
        let mut c = gdsf(30);
        c.insert(Item::new(1, 10, 10)); // priority 1
        c.insert(Item::new(2, 10, 20)); // 2
        c.insert(Item::new(3, 10, 90)); // 9
                                        // Needs two victims: L becomes the priority of the last one.
        let gone = c.insert(Item::new(4, 20, 100)); // 5
        assert_eq!(gone.iter().map(|i| i.key).collect::<Vec<_>>(), [1, 2]);
        assert_eq!((c.inflation(), c.priority(4)), (2.0, Some(5.0)));
        c.hit(3); // 2 + 2 x 9
        assert_eq!(c.priority(3), Some(20.0));
    }

    #[test]
    fn a_newcomer_among_the_lowest_is_refused_and_evicts_nothing() {
        let mut c = gdsf(20);
        c.insert(Item::new(1, 10, 10)); // 1
        c.insert(Item::new(2, 10, 90)); // 9
        let big = Item::new(3, 15, 75); // 5: beats 1, not 2, and needs both
        assert_eq!(c.insert(big), [big]);
        assert_eq!((c.len(), c.used(), c.inflation()), (2, 20, 5.0));
    }

    #[test]
    fn equal_priorities_leave_in_order_of_last_use() {
        let mut c = gdsf(3);
        for k in 1..=3 {
            c.insert(Item::new(k, 1, 1));
        }
        assert_eq!(c.insert(Item::new(4, 1, 1))[0].key, 1);
    }
}
