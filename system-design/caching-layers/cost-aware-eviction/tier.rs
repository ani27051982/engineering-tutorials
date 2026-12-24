//! Memory and flash together: one [`EvictionPolicy`] over the values in
//! memory, and an optional [`Flash`] tier that is offered what leaves.
//!
//! A read has a shared part and an exclusive part, like the policies:
//!
//! 1. [`TieredCache::lookup`] (shared): in memory? If the policy has to
//!    reorder something, the answer says so and the caller calls
//!    [`TieredCache::promote`] with exclusive access.
//! 2. [`TieredCache::flash_get`] (exclusive): in flash? Then the item goes
//!    back into memory. It also stays in flash, so when it leaves memory
//!    again it needs no second write.
//! 3. [`TieredCache::fill`] (exclusive): store what the database returned.
//!
//! Author: Animesh Kumar Dubey

use crate::flash::{Flash, FlashConfig};
use crate::policy::{EvictionPolicy, Item, Touch};
use crate::rng::IdMap;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};

/// The answer of [`TieredCache::lookup`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Lookup<V> {
    /// In memory. If `exclusive`, call [`TieredCache::promote`].
    Hit {
        /// The cached value.
        value: V,
        /// The policy still has to reorder.
        exclusive: bool,
    },
    /// Not in memory.
    Miss,
}

struct Entry<V> {
    item: Item,
    value: V,
    /// Read again since it was stored: what [`crate::flash::Admission::Reread`]
    /// asks. SIEVE's bit can't answer, its hand clears it.
    reread: AtomicBool,
}

/// What the cache did, for reports and metrics.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct TierStats {
    /// Hits in memory.
    pub memory_hits: u64,
    /// Hits in flash.
    pub flash_hits: u64,
    /// Memory hits that needed the exclusive lock.
    pub exclusive_hits: u64,
    /// Memory hits that wrote a counter byte under the shared lock.
    pub counter_writes: u64,
    /// Items that left memory (or were refused) to make room.
    pub evictions: u64,
}

/// A memory cache with an optional flash tier behind it.
pub struct TieredCache<V> {
    policy: Box<dyn EvictionPolicy>,
    entries: IdMap<u64, Entry<V>>,
    flash: Option<Flash<V>>,
    // Counted under the shared lock, so they have to be atomic.
    memory_hits: AtomicU64,
    exclusive_hits: AtomicU64,
    counter_writes: AtomicU64,
    flash_hits: u64,
    evictions: u64,
}

impl<V: Clone> TieredCache<V> {
    /// A cache with this policy, and flash if configured.
    pub fn new(policy: Box<dyn EvictionPolicy>, flash: Option<FlashConfig>) -> Self {
        TieredCache {
            policy,
            entries: IdMap::default(),
            flash: flash.map(Flash::new),
            memory_hits: AtomicU64::new(0),
            exclusive_hits: AtomicU64::new(0),
            counter_writes: AtomicU64::new(0),
            flash_hits: 0,
            evictions: 0,
        }
    }

    /// The policy, for its queues and counters.
    pub fn policy(&self) -> &dyn EvictionPolicy {
        self.policy.as_ref()
    }

    /// The flash tier.
    pub fn flash(&self) -> Option<&Flash<V>> {
        self.flash.as_ref()
    }

    /// The flash tier, to fail or recover it.
    pub fn flash_mut(&mut self) -> Option<&mut Flash<V>> {
        self.flash.as_mut()
    }

    /// The counters.
    pub fn stats(&self) -> TierStats {
        TierStats {
            memory_hits: self.memory_hits.load(Ordering::Relaxed),
            exclusive_hits: self.exclusive_hits.load(Ordering::Relaxed),
            counter_writes: self.counter_writes.load(Ordering::Relaxed),
            flash_hits: self.flash_hits,
            evictions: self.evictions,
        }
    }

    /// Whether `key` is in memory and in flash. Not a read: it changes
    /// nothing the policy looks at.
    pub fn holds(&self, key: u64) -> (bool, bool) {
        let in_flash = self.flash.as_ref().and_then(|f| f.get(key));
        (self.entries.contains_key(&key), in_flash.is_some())
    }

    /// Look in memory, with shared access.
    pub fn lookup(&self, key: u64) -> Lookup<V> {
        let Some(e) = self.entries.get(&key) else {
            return Lookup::Miss;
        };
        self.memory_hits.fetch_add(1, Ordering::Relaxed);
        if !e.reread.load(Ordering::Relaxed) {
            e.reread.store(true, Ordering::Relaxed);
        }
        let touch = self.policy.touch(key);
        if touch == (Touch::Shared { wrote: true }) {
            self.counter_writes.fetch_add(1, Ordering::Relaxed);
        }
        Lookup::Hit {
            value: e.value.clone(),
            exclusive: touch == Touch::Exclusive,
        }
    }

    /// Finish a hit that needs exclusive access.
    pub fn promote(&mut self, key: u64) {
        *self.exclusive_hits.get_mut() += 1;
        self.policy.hit(key);
    }

    /// Look in flash; a hit is copied back into memory.
    pub fn flash_get(&mut self, key: u64, now_us: u64) -> Option<V> {
        let (item, value) = self.flash.as_ref()?.get(key)?;
        self.flash_hits += 1;
        self.fill(item, value.clone(), now_us);
        Some(value)
    }

    /// Store an item read from the database (or from flash).
    pub fn fill(&mut self, item: Item, value: V, now_us: u64) {
        // Two readers can miss on the same key and both come here. The
        // second must not insert it again: the policy would hold two nodes.
        if self.entries.contains_key(&item.key) {
            return;
        }
        let entry = Entry {
            item,
            value,
            reread: AtomicBool::new(false),
        };
        self.entries.insert(item.key, entry);
        for gone in self.policy.insert(item) {
            self.evictions += 1;
            let e = self.entries.remove(&gone.key);
            if let (Some(e), Some(flash)) = (e, &mut self.flash) {
                flash.offer(e.item, e.value, e.reread.into_inner(), now_us);
            }
        }
    }

    /// The row changed: drop the key from **both** tiers.
    pub fn invalidate(&mut self, key: u64) {
        self.entries.remove(&key);
        self.policy.remove(key);
        if let Some(flash) = &mut self.flash {
            flash.remove(key);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::flash::{Admission, Offer};
    use crate::policy::PolicyKind;

    fn one(key: u64) -> Item {
        Item::new(key, 1, 1)
    }

    fn cache(kind: PolicyKind, admission: Admission) -> TieredCache<u64> {
        let flash = FlashConfig {
            capacity: 100,
            admission,
            budget_per_day: None,
            remember: 100,
        };
        TieredCache::new(kind.build(2, 2), Some(flash))
    }

    fn hit(value: u64, exclusive: bool) -> Lookup<u64> {
        Lookup::Hit { value, exclusive }
    }

    #[test]
    fn an_item_moves_from_memory_to_flash_and_back() {
        let mut c = cache(PolicyKind::Lru, Admission::All);
        for k in 1..=3 {
            c.fill(one(k), k * 10, 0);
        }
        assert_eq!(c.lookup(1), Lookup::Miss);
        assert_eq!((c.holds(1), c.holds(2)), ((false, true), (true, false)));
        assert_eq!(c.flash_get(1, 0), Some(10));
        assert_eq!(c.lookup(1), hit(10, true));
        assert_eq!(c.flash_get(99, 0), None);
        // 2 was written to flash when 1 came back. Push 1 out again: flash
        // still holds it, so nothing is written.
        c.fill(one(4), 40, 0);
        c.fill(one(5), 50, 0);
        let f = c.flash().unwrap();
        assert_eq!(f.offers(Offer::AlreadyThere), 1);
        assert_eq!(f.written_bytes(), 3);
        assert_eq!((c.stats().flash_hits, c.stats().evictions), (1, 4));
    }

    #[test]
    fn the_reread_rule_sees_reads_in_memory() {
        let mut c = cache(PolicyKind::Sieve, Admission::Reread);
        c.fill(one(1), 10, 0);
        c.fill(one(2), 20, 0);
        assert_eq!(c.lookup(1), hit(10, false));
        for k in 3..=6 {
            c.fill(one(k), 0, 0);
        }
        assert!(c.flash().unwrap().get(1).is_some(), "read twice");
        assert!(c.flash().unwrap().get(2).is_none(), "read once");
    }

    #[test]
    fn stats_count_locks_and_counter_writes() {
        let mut c = cache(PolicyKind::S3Fifo, Admission::All);
        c.fill(one(1), 10, 0);
        for _ in 0..5 {
            assert_eq!(c.lookup(1), hit(10, false));
        }
        let s = c.stats();
        assert_eq!(
            (s.memory_hits, s.counter_writes, s.exclusive_hits),
            (5, 3, 0)
        );
        let mut c = cache(PolicyKind::Lru, Admission::All);
        c.fill(one(1), 10, 0);
        assert_eq!(c.lookup(1), hit(10, true));
        c.promote(1);
        assert_eq!((c.stats().exclusive_hits, c.policy().len()), (1, 1));
    }

    #[test]
    fn a_cache_without_flash_drops_what_leaves() {
        let mut c: TieredCache<u64> = TieredCache::new(PolicyKind::Lru.build(1, 1), None);
        c.fill(one(1), 10, 0);
        c.fill(one(2), 20, 0);
        assert_eq!(c.flash_get(1, 0), None);
        assert!(c.flash_mut().is_none());
        c.invalidate(2);
        assert_eq!(c.lookup(2), Lookup::Miss);
        assert!(c.policy().is_empty());
    }
}
