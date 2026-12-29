//! L1: the in-process near cache, one per application instance.
//!
//! An L1 hit costs a hash lookup (microseconds) instead of a network round
//! trip to L2 (hundreds of microseconds) or a database query
//! (milliseconds), and it keeps working when L2 is down. Its cost is that
//! every instance holds its own copy, so a write must reach 50 copies, and
//! any copy that misses the news serves stale data. This module bounds both:
//!
//! * **Bounded size, with a choice of policy** ([`Policy`]): plain LRU;
//!   segmented LRU (new keys enter a probation segment, a second hit
//!   promotes them to a protected one, so a scan cannot flush the hot set);
//!   or W-TinyLFU (Caffeine's policy: a 1% LRU window in front of a
//!   segmented main area, and a [`FrequencySketch`] that admits a key
//!   leaving the window only if it is read more often than the main area's
//!   eviction victim).
//! * **A short TTL with jitter.** A lost invalidation leaves a stale entry
//!   for at most the TTL (plus the jitter); the jitter spreads expiries so
//!   keys loaded together do not all reload together.
//! * **Versioned entries.** Every value carries the database row version. A
//!   put with an older version than the entry held is refused, and every
//!   write this cache hears of (an invalidation, or its own instance's
//!   write) leaves a short-lived *floor* (the newest version known for the
//!   key) so a slow fetch that started before the write cannot insert the
//!   old value later. The floor stays when the new version is stored,
//!   because that entry can be evicted before the slow fetch ends. An
//!   invalidation older than the entry is ignored (reordered or duplicate
//!   messages).
//! * **Negative entries.** "This id does not exist" is cached too (with a
//!   shorter TTL), so a client asking for missing ids does not reach the
//!   database every time.
//!
//! Time is passed in (`now_us`), so the simulation and the tests run on a
//! virtual clock.
//!
//! Author: Animesh Kumar Dubey

use crate::lru::Lru;
use crate::rng::{IdMap, SplitMix64};
use crate::sketch::FrequencySketch;

/// Eviction and admission policy of the near cache.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Policy {
    /// One LRU list; every new key is admitted.
    Lru,
    /// Segmented LRU: 20% probation, 80% protected; every new key is
    /// admitted to probation.
    Slru,
    /// W-TinyLFU: 1% window LRU, then a segmented main area guarded by a
    /// frequency sketch.
    WTinyLfu,
}

impl Policy {
    /// Name used in reports and labels.
    pub fn as_str(self) -> &'static str {
        match self {
            Policy::Lru => "lru",
            Policy::Slru => "slru",
            Policy::WTinyLfu => "w-tinylfu",
        }
    }
}

/// Settings of one near cache.
#[derive(Debug, Clone)]
pub struct L1Config {
    /// Entries held at most.
    pub capacity: usize,
    /// Eviction and admission policy.
    pub policy: Policy,
    /// Time to live of a value.
    pub ttl_ms: u64,
    /// Time to live of a negative ("does not exist") entry; 0 disables
    /// negative caching.
    pub negative_ttl_ms: u64,
    /// TTL jitter: each entry lives `ttl x (1 +- jitter)` (0.1 = +-10%).
    pub jitter: f64,
    /// Refuse older versions (and keep invalidation floors). Off only to
    /// show the race it prevents.
    pub versioned: bool,
    /// Bookkeeping bytes per entry on top of the value (key, version,
    /// expiry, list links, map slot): used for the memory estimate.
    pub entry_overhead_bytes: usize,
    /// Seed for the jitter.
    pub seed: u64,
}

impl Default for L1Config {
    fn default() -> Self {
        L1Config {
            capacity: 2_000,
            policy: Policy::WTinyLfu,
            ttl_ms: 10_000,
            negative_ttl_ms: 2_000,
            jitter: 0.1,
            versioned: true,
            entry_overhead_bytes: 96,
            seed: 1,
        }
    }
}

/// One cached value: the version it had in the database, the value
/// (`None` means "the row does not exist"), its expiry and its size.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Entry<V> {
    /// Database row version (0 for "does not exist").
    pub version: u64,
    /// The value, or `None` for a negative entry.
    pub value: Option<V>,
    /// Expiry time, microseconds.
    pub expires_us: u64,
    /// Value size in bytes (for the memory estimate).
    pub size: u32,
}

/// What a put did.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PutOutcome {
    /// Stored (new key, or replaced an entry of the same or an older version).
    Stored,
    /// Refused: the cache already holds, or has been told about, a newer version.
    RejectedOlder,
    /// Not stored: negative caching is off and the value was a "does not exist".
    Skipped,
}

/// Counters of one near cache.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct L1Stats {
    /// Lookups that found a live value.
    pub hits: u64,
    /// Lookups that found a live negative entry.
    pub negative_hits: u64,
    /// Lookups that found nothing (or only an expired entry).
    pub misses: u64,
    /// Entries found expired at lookup.
    pub expired: u64,
    /// Puts stored.
    pub puts: u64,
    /// Puts refused as older than what the cache knew.
    pub rejected_older: u64,
    /// Entries evicted to stay within the capacity.
    pub evictions: u64,
    /// Candidates W-TinyLFU refused to admit to the main area.
    pub rejected_admission: u64,
    /// Invalidations that removed an entry. (One for a key not held only
    /// leaves a floor and is counted in neither field.)
    pub invalidations_applied: u64,
    /// Invalidations ignored because the entry was already as new.
    pub invalidations_ignored: u64,
    /// Times the floor table was full of live floors and lost its older half.
    pub floor_overflows: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Seg {
    Window,
    Probation,
    Protected,
}

/// The near cache.
#[derive(Debug, Clone)]
pub struct NearCache<V> {
    cfg: L1Config,
    window: Lru<Entry<V>>,
    probation: Lru<Entry<V>>,
    protected: Lru<Entry<V>>,
    window_cap: usize,
    main_cap: usize,
    protected_cap: usize,
    sketch: Option<FrequencySketch>,
    floor: IdMap<u64, (u64, u64)>, // key -> (version, expires_us)
    rng: SplitMix64,
    bytes: usize,
    stats: L1Stats,
}

impl<V: Clone> NearCache<V> {
    /// An empty near cache.
    pub fn new(cfg: L1Config) -> Self {
        let cap = cfg.capacity.max(1);
        let (window_cap, main_cap) = match cfg.policy {
            Policy::Lru | Policy::Slru => (0, cap),
            Policy::WTinyLfu if cap == 1 => (0, 1),
            Policy::WTinyLfu => {
                let w = (cap / 100).max(1);
                (w, cap - w)
            }
        };
        let protected_cap = match cfg.policy {
            Policy::Lru => 0,
            _ => main_cap * 8 / 10,
        };
        let sketch = (cfg.policy == Policy::WTinyLfu).then(|| FrequencySketch::new(cap));
        NearCache {
            window: Lru::new(usize::MAX),
            probation: Lru::new(usize::MAX),
            protected: Lru::new(usize::MAX),
            window_cap,
            main_cap,
            protected_cap,
            sketch,
            floor: IdMap::default(),
            rng: SplitMix64::new(cfg.seed),
            bytes: 0,
            stats: L1Stats::default(),
            cfg,
        }
    }

    /// The settings.
    pub fn config(&self) -> &L1Config {
        &self.cfg
    }

    /// The counters.
    pub fn stats(&self) -> &L1Stats {
        &self.stats
    }

    /// Entries held.
    pub fn len(&self) -> usize {
        self.window.len() + self.probation.len() + self.protected.len()
    }

    /// True when empty.
    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }

    /// Bytes used: values plus per-entry overhead plus the sketch plus the
    /// invalidation floors (24 bytes each).
    pub fn memory_bytes(&self) -> usize {
        self.bytes
            + self.len() * self.cfg.entry_overhead_bytes
            + self.sketch.as_ref().map_or(0, |s| s.bytes())
            + self.floor.len() * 24
    }

    /// Live invalidation floors.
    pub fn floors(&self) -> usize {
        self.floor.len()
    }

    /// The sketch's frequency estimate for `key` (0 without a sketch).
    pub fn frequency(&self, key: u64) -> u8 {
        self.sketch.as_ref().map_or(0, |s| s.frequency(key))
    }

    fn seg_of(&self, key: u64) -> Option<Seg> {
        if self.window.contains(key) {
            Some(Seg::Window)
        } else if self.probation.contains(key) {
            Some(Seg::Probation)
        } else if self.protected.contains(key) {
            Some(Seg::Protected)
        } else {
            None
        }
    }

    fn list(&mut self, s: Seg) -> &mut Lru<Entry<V>> {
        match s {
            Seg::Window => &mut self.window,
            Seg::Probation => &mut self.probation,
            Seg::Protected => &mut self.protected,
        }
    }

    /// The entry for `key` without touching recency or counters.
    pub fn peek(&self, key: u64) -> Option<&Entry<V>> {
        self.window
            .peek(key)
            .or_else(|| self.probation.peek(key))
            .or_else(|| self.protected.peek(key))
    }

    fn drop_entry(&mut self, key: u64) -> Option<Entry<V>> {
        let s = self.seg_of(key)?;
        let e = self.list(s).remove(key)?;
        self.bytes -= e.size as usize;
        Some(e)
    }

    /// Look `key` up at `now_us`. `Some((version, value))` on a hit
    /// (`value == None` is a negative hit); `None` on a miss. Every lookup,
    /// hit or miss, is counted in the frequency sketch.
    pub fn get(&mut self, key: u64, now_us: u64) -> Option<(u64, Option<V>)> {
        if let Some(sk) = self.sketch.as_mut() {
            sk.increment(key);
        }
        let Some(seg) = self.seg_of(key) else {
            self.stats.misses += 1;
            return None;
        };
        let expired = self
            .list(seg)
            .peek(key)
            .is_some_and(|e| e.expires_us <= now_us);
        if expired {
            self.drop_entry(key);
            self.stats.expired += 1;
            self.stats.misses += 1;
            return None;
        }
        let e = match (self.cfg.policy, seg) {
            // A second hit in probation promotes to protected; if protected
            // is full its least recently used entry goes back to probation.
            (Policy::Slru | Policy::WTinyLfu, Seg::Probation) => {
                let e = self.probation.remove(key).expect("present");
                self.protected.insert(key, e.clone());
                if self.protected.len() > self.protected_cap {
                    if let Some((k, d)) = self.protected.pop_lru() {
                        self.probation.insert(k, d);
                    }
                }
                e
            }
            _ => self.list(seg).get(key).expect("present").clone(),
        };
        if e.value.is_some() {
            self.stats.hits += 1;
        } else {
            self.stats.negative_hits += 1;
        }
        Some((e.version, e.value))
    }

    fn ttl_us(&mut self, negative: bool) -> u64 {
        let base = if negative {
            self.cfg.negative_ttl_ms
        } else {
            self.cfg.ttl_ms
        } as f64
            * 1000.0;
        let j = self.cfg.jitter;
        let f = if j > 0.0 {
            1.0 + j * (2.0 * self.rng.next_f64() - 1.0)
        } else {
            1.0
        };
        (base * f) as u64
    }

    /// Store `value` (`None` = "does not exist") at `version`.
    pub fn put(
        &mut self,
        key: u64,
        version: u64,
        value: Option<V>,
        size: u32,
        now_us: u64,
    ) -> PutOutcome {
        if value.is_none() && self.cfg.negative_ttl_ms == 0 {
            return PutOutcome::Skipped;
        }
        if self.cfg.versioned {
            let held = self.peek(key).map(|e| e.version);
            let floor = self
                .floor
                .get(&key)
                .filter(|(_, exp)| *exp > now_us)
                .map(|(v, _)| *v);
            if held.is_some_and(|h| h > version) || floor.is_some_and(|f| f > version) {
                self.stats.rejected_older += 1;
                return PutOutcome::RejectedOlder;
            }
            // The floor stays: the entry stored here can be evicted (a new
            // key waits in a window of 1%) before a slow fetch of an older
            // version ends.
            if let Some(f) = self.floor.get_mut(&key) {
                f.0 = f.0.max(version);
            }
        }
        let expires_us = now_us + self.ttl_us(value.is_none());
        let entry = Entry {
            version,
            value,
            expires_us,
            size,
        };
        self.stats.puts += 1;
        if let Some(seg) = self.seg_of(key) {
            // Replace in place (and mark as recently used in its segment).
            let old_size = self.list(seg).peek(key).map_or(0, |e| e.size as usize);
            self.bytes = self.bytes - old_size + size as usize;
            self.list(seg).insert(key, entry);
            return PutOutcome::Stored;
        }
        self.bytes += size as usize;
        match self.cfg.policy {
            Policy::Lru => {
                self.probation.insert(key, entry);
                if self.probation.len() > self.main_cap {
                    self.evict_from(Seg::Probation);
                }
            }
            Policy::Slru => {
                self.probation.insert(key, entry);
                if self.probation.len() + self.protected.len() > self.main_cap {
                    let from = if self.probation.len() > 1 || self.protected.is_empty() {
                        Seg::Probation
                    } else {
                        Seg::Protected
                    };
                    self.evict_from(from);
                }
            }
            Policy::WTinyLfu => {
                if self.window_cap == 0 {
                    // A cache of one entry: no window, plain replacement.
                    self.probation.insert(key, entry);
                    if self.probation.len() > self.main_cap {
                        self.evict_from(Seg::Probation);
                    }
                    return PutOutcome::Stored;
                }
                self.window.insert(key, entry);
                while self.window.len() > self.window_cap {
                    let (ck, ce) = self.window.pop_lru().expect("window not empty");
                    self.admit(ck, ce);
                }
            }
        }
        PutOutcome::Stored
    }

    /// W-TinyLFU admission: the window's victim enters the main area if
    /// there is room, or if it is read more often than the main area's
    /// victim (the LRU end of probation).
    fn admit(&mut self, key: u64, entry: Entry<V>) {
        if self.probation.len() + self.protected.len() < self.main_cap {
            self.probation.insert(key, entry);
            return;
        }
        let victim = self
            .probation
            .lru_key()
            .or_else(|| self.protected.lru_key());
        let Some(victim) = victim else {
            self.bytes -= entry.size as usize;
            self.stats.rejected_admission += 1;
            return;
        };
        let sk = self.sketch.as_ref().expect("w-tinylfu has a sketch");
        if sk.frequency(key) > sk.frequency(victim) {
            let seg = self.seg_of(victim).expect("victim present");
            self.evict_key(victim, seg);
            self.probation.insert(key, entry);
        } else {
            self.bytes -= entry.size as usize;
            self.stats.rejected_admission += 1;
            self.stats.evictions += 1;
        }
    }

    fn evict_from(&mut self, seg: Seg) {
        if let Some(k) = self.list(seg).lru_key() {
            self.evict_key(k, seg);
        }
    }

    fn evict_key(&mut self, key: u64, seg: Seg) {
        if let Some(e) = self.list(seg).remove(key) {
            self.bytes -= e.size as usize;
            self.stats.evictions += 1;
        }
    }

    /// Store the value this cache's own instance just committed: a put that
    /// also leaves a floor, because the bus does not tell the writer about
    /// its own write.
    pub fn put_own_write(
        &mut self,
        key: u64,
        version: u64,
        value: V,
        size: u32,
        now_us: u64,
    ) -> PutOutcome {
        if self.cfg.versioned {
            self.set_floor(key, version, now_us);
        }
        self.put(key, version, Some(value), size, now_us)
    }

    /// Apply an invalidation for `key` at `version` (the version the writer
    /// committed). Returns true if it removed an entry. It always leaves a
    /// floor, also when the entry held is new enough and stays.
    pub fn invalidate(&mut self, key: u64, version: u64, now_us: u64) -> bool {
        if !self.cfg.versioned {
            let removed = self.drop_entry(key).is_some();
            if removed {
                self.stats.invalidations_applied += 1;
            } else {
                self.stats.invalidations_ignored += 1;
            }
            return removed;
        }
        self.set_floor(key, version, now_us);
        if self.peek(key).is_some_and(|e| e.version >= version) {
            self.stats.invalidations_ignored += 1;
            return false;
        }
        let removed = self.drop_entry(key).is_some();
        if removed {
            self.stats.invalidations_applied += 1;
        }
        removed
    }

    fn set_floor(&mut self, key: u64, version: u64, now_us: u64) {
        let limit = self.cfg.capacity.max(16);
        if self.floor.len() >= limit && !self.floor.contains_key(&key) {
            self.floor.retain(|_, (_, exp)| *exp > now_us);
            if self.floor.len() >= limit {
                // All alive: give up the older half. The newest writes are
                // the ones a fetch still running can have missed.
                let mut ends: Vec<u64> = self.floor.values().map(|(_, exp)| *exp).collect();
                let (_, median, _) = ends.select_nth_unstable(limit / 2);
                let median = *median;
                self.floor.retain(|_, (_, exp)| *exp > median);
                self.stats.floor_overflows += 1;
            }
        }
        let expires = now_us + self.cfg.ttl_ms * 1000;
        let f = self.floor.entry(key).or_insert((0, 0));
        f.0 = f.0.max(version);
        f.1 = expires;
    }

    /// Remove `key` (no floor).
    pub fn remove(&mut self, key: u64) -> bool {
        self.drop_entry(key).is_some()
    }

    /// Drop every entry and floor.
    pub fn clear(&mut self) {
        self.window.clear();
        self.probation.clear();
        self.protected.clear();
        self.floor.clear();
        self.bytes = 0;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cfg(policy: Policy, capacity: usize) -> L1Config {
        L1Config {
            capacity,
            policy,
            jitter: 0.0,
            ..L1Config::default()
        }
    }

    const S: u64 = 1_000_000; // one second in microseconds

    #[test]
    fn hits_misses_ttl_and_negative_entries() {
        let mut c: NearCache<&str> = NearCache::new(cfg(Policy::Lru, 10));
        assert_eq!(c.get(1, 0), None);
        assert_eq!(c.put(1, 3, Some("v3"), 100, 0), PutOutcome::Stored);
        assert_eq!(c.get(1, 5 * S), Some((3, Some("v3"))));
        assert_eq!(c.get(1, 10 * S), None, "expired after the 10 s TTL");
        assert_eq!(c.stats().expired, 1);
        c.put(2, 0, None, 0, 0);
        assert_eq!(c.get(2, S), Some((0, None)), "negative hit");
        assert_eq!(c.get(2, 2 * S), None, "negative TTL is 2 s");
        let s = c.stats();
        assert_eq!((s.hits, s.negative_hits, s.misses), (1, 1, 3));
        let mut off: NearCache<&str> = NearCache::new(L1Config {
            negative_ttl_ms: 0,
            ..cfg(Policy::Lru, 10)
        });
        assert_eq!(off.put(2, 0, None, 0, 0), PutOutcome::Skipped);
    }

    #[test]
    fn versions_never_go_backwards() {
        let mut c: NearCache<u32> = NearCache::new(cfg(Policy::WTinyLfu, 100));
        c.put(7, 5, Some(5), 8, 0);
        assert_eq!(c.put(7, 4, Some(4), 8, 1), PutOutcome::RejectedOlder);
        assert_eq!(c.get(7, 2), Some((5, Some(5))));
        // An older (reordered) invalidation is ignored; a newer one removes.
        assert!(!c.invalidate(7, 5, 3));
        assert!(c.peek(7).is_some());
        assert!(c.invalidate(7, 6, 4));
        assert!(c.peek(7).is_none());
        // The floor stops a slow fetch from putting version 5 back.
        assert_eq!(c.put(7, 5, Some(5), 8, 5), PutOutcome::RejectedOlder);
        assert_eq!(c.put(7, 6, Some(6), 8, 6), PutOutcome::Stored);
        assert_eq!(c.floors(), 1, "the floor outlives the entry it let in");
        assert!(c.remove(7));
        assert_eq!(c.put(7, 5, Some(5), 8, 7), PutOutcome::RejectedOlder);
        let s = c.stats();
        assert_eq!(
            (
                s.rejected_older,
                s.invalidations_applied,
                s.invalidations_ignored
            ),
            (3, 1, 1)
        );
    }

    #[test]
    fn unversioned_cache_accepts_the_stale_populate() {
        let mut c: NearCache<u32> = NearCache::new(L1Config {
            versioned: false,
            ..cfg(Policy::Lru, 10)
        });
        c.put(7, 5, Some(5), 8, 0);
        c.invalidate(7, 6, 1);
        assert_eq!(c.put(7, 5, Some(5), 8, 2), PutOutcome::Stored);
        assert_eq!(c.get(7, 3), Some((5, Some(5))));
    }

    #[test]
    fn slru_protects_the_hot_set_from_a_scan() {
        let mut lru: NearCache<()> = NearCache::new(cfg(Policy::Lru, 10));
        let mut slru: NearCache<()> = NearCache::new(cfg(Policy::Slru, 10));
        for c in [&mut lru, &mut slru] {
            for k in 1..=5 {
                c.put(k, 1, Some(()), 1, 0);
                c.get(k, 0); // second touch: promoted in SLRU
            }
            for k in 100..120 {
                c.put(k, 1, Some(()), 1, 0); // a one-pass scan
            }
        }
        let hot = |c: &NearCache<()>| (1..=5).filter(|&k| c.peek(k).is_some()).count();
        assert_eq!(hot(&lru), 0, "LRU: the scan flushed the hot keys");
        assert_eq!(hot(&slru), 5, "SLRU: the hot keys are in protected");
        assert_eq!(slru.len(), 10);
    }

    #[test]
    fn w_tinylfu_admits_by_frequency() {
        let mut c: NearCache<()> = NearCache::new(cfg(Policy::WTinyLfu, 100));
        assert_eq!((c.window_cap, c.main_cap, c.protected_cap), (1, 99, 79));
        for k in 1..=100 {
            for _ in 0..3 {
                c.get(k, 0);
            }
            c.put(k, 1, Some(()), 10, 0);
        }
        assert_eq!(c.len(), 100);
        // A burst of keys read once each: none displaces a key read 3 times.
        for k in 1000..1500 {
            c.get(k, 0);
            c.put(k, 1, Some(()), 10, 0);
        }
        let kept = (1..=100).filter(|&k| c.peek(k).is_some()).count();
        assert!(kept >= 99, "kept {kept}");
        assert!(c.stats().rejected_admission >= 499);
        assert_eq!(c.len(), 100);
        assert_eq!(c.memory_bytes(), 100 * 10 + 100 * 96 + 4 * 512 / 2);
        // A key read often enough is admitted.
        for _ in 0..6 {
            c.get(5000, 0);
        }
        c.put(5000, 1, Some(()), 10, 0);
        c.put(5001, 1, Some(()), 10, 0); // pushes 5000 out of the window
        assert!(c.peek(5000).is_some(), "frequent key admitted to main");
    }

    #[test]
    fn jitter_spreads_expiry_within_bounds() {
        let mut c: NearCache<()> = NearCache::new(L1Config {
            jitter: 0.1,
            ..cfg(Policy::Lru, 1000)
        });
        for k in 0..1000 {
            c.put(k, 1, Some(()), 1, 0);
        }
        let exp: Vec<u64> = (0..1000).map(|k| c.peek(k).unwrap().expires_us).collect();
        let (lo, hi) = (*exp.iter().min().unwrap(), *exp.iter().max().unwrap());
        assert!(lo >= 9 * S && hi <= 11 * S, "{lo} {hi}");
        assert!(hi - lo > S, "spread over more than a second");
    }

    #[test]
    fn floors_are_bounded() {
        let mut c: NearCache<()> = NearCache::new(cfg(Policy::Lru, 16));
        for k in 0..100 {
            c.invalidate(k, 1, 0);
        }
        assert!(c.floors() <= 16, "{}", c.floors());
        assert!(c.stats().floor_overflows > 0);
        // Expired floors are pruned before anything is cleared.
        let mut d: NearCache<()> = NearCache::new(cfg(Policy::Lru, 16));
        for k in 0..16 {
            d.invalidate(k, 1, 0);
        }
        d.invalidate(99, 1, 11 * S);
        assert_eq!((d.floors(), d.stats().floor_overflows), (1, 0));
    }
}
