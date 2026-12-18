//! A celebrity key: one key that takes a big share of all traffic. Moving
//! partitions cannot help (the key's partition goes wherever it goes, with
//! all its load), range splits cannot help (a range of one key does not
//! split), so the key itself is split.
//!
//! * **Detection** ([`SpaceSaving`]): the top keys by request count, in a
//!   fixed number of counters (Metwally, Agrawal and El Abbadi's Space-Saving
//!   algorithm). A key above a share threshold is flagged.
//! * **Write splitting** (a like counter): writes go to `key#r` for a
//!   random `r < K`, spreading them over up to `K` partitions; a read sums
//!   all `K` sub-keys (read cost x K).
//! * **Read splitting** (a profile everyone reads): the value is copied to
//!   `key#0..K`; a read picks one copy, a write updates all `K` (write cost
//!   x K, and copies can disagree for a moment).
//!
//! Author: Animesh Kumar Dubey

use crate::cluster::partition_of;
use crate::rng::SplitMix64;
use std::collections::BTreeMap;

/// Space-Saving top-k counter: `capacity` counters; a new key takes over
/// the smallest counter and inherits its count as its possible error (so
/// `count` is an upper bound and `count - error` a lower bound, and any key
/// with more than `total / capacity` requests is always kept).
#[derive(Debug, Clone)]
pub struct SpaceSaving {
    capacity: usize,
    counts: BTreeMap<String, (u64, u64)>,
    /// Requests seen.
    pub total: u64,
}

impl SpaceSaving {
    /// A counter with `capacity` slots.
    pub fn new(capacity: usize) -> Self {
        SpaceSaving {
            capacity,
            counts: BTreeMap::new(),
            total: 0,
        }
    }

    /// Count one request for `key`.
    pub fn observe(&mut self, key: &str) {
        self.total += 1;
        if let Some(c) = self.counts.get_mut(key) {
            c.0 += 1;
            return;
        }
        if self.counts.len() < self.capacity {
            self.counts.insert(key.to_string(), (1, 0));
            return;
        }
        let (min_key, min) = self
            .counts
            .iter()
            .min_by_key(|(k, c)| (c.0, std::cmp::Reverse((*k).clone())))
            .map(|(k, c)| (k.clone(), c.0))
            .expect("full");
        self.counts.remove(&min_key);
        self.counts.insert(key.to_string(), (min + 1, min));
    }

    /// Keys whose guaranteed count (`count - error`) is at least `share` of
    /// the total, biggest first, with that guaranteed count.
    pub fn hot(&self, share: f64) -> Vec<(String, u64)> {
        let mut v: Vec<(String, u64)> = self
            .counts
            .iter()
            .map(|(k, &(c, e))| (k.clone(), c - e))
            .filter(|(_, g)| *g as f64 >= share * self.total as f64)
            .collect();
        v.sort_by(|a, b| b.1.cmp(&a.1).then(a.0.cmp(&b.0)));
        v
    }
}

/// The sub-key a split key's `i`-th part is stored under.
pub fn sub_key(key: &str, i: u32) -> String {
    format!("{key}#{i}")
}

/// `parts` sub-keys of `key` that land on distinct partitions (salts are
/// tried in order and a salt whose partition is taken is skipped), so the
/// parts really spread. Falls back to repeats if `parts > partitions`.
pub fn spread_sub_keys(key: &str, parts: u32, partitions: u32) -> Vec<String> {
    let mut seen = std::collections::BTreeSet::new();
    let mut out = Vec::new();
    let mut salt = 0;
    while (out.len() as u32) < parts && salt < 100_000 {
        let k = sub_key(key, salt);
        if seen.insert(partition_of(&k, partitions)) || seen.len() as u32 >= partitions {
            out.push(k);
        }
        salt += 1;
    }
    out
}

/// One row of the key-splitting comparison.
#[derive(Debug, Clone, PartialEq)]
pub struct SplitRow {
    /// Parts the hot key is split into (1 = not split).
    pub parts: u32,
    /// Reads of the hot key served from a sum cached in the application
    /// for 100 ms instead of fanning in every time.
    pub cached_reads: bool,
    /// Busiest node's requests over the mean.
    pub max_over_mean: f64,
    /// Store requests per client request (reads of a split counter fan in;
    /// a cache absorbs most of them).
    pub amplification: f64,
}

/// `requests` client requests over 10 s on `nodes` nodes with `partitions`
/// partitions (partition `p` on node `p mod nodes`): `hot_share` of them go
/// to one key (a like counter: 90% increments, 10% reads, split for
/// writes), the rest spread over 100,000 ordinary keys.
pub fn split_hot_key(
    requests: u64,
    hot_share: f64,
    nodes: u32,
    partitions: u32,
    parts: u32,
    cached_reads: bool,
    seed: u64,
) -> SplitRow {
    let mut rng = SplitMix64::new(seed);
    let mut load = vec![0u64; nodes as usize];
    let mut served = 0u64;
    let node_of = |key: &str| (partition_of(key, partitions) % nodes) as usize;
    let subs = spread_sub_keys("celebrity", parts, partitions);
    let duration_ms = 10_000u64;
    let mut cache_until_ms = 0u64;
    for i in 0..requests {
        let now_ms = i * duration_ms / requests;
        if rng.chance(hot_share) {
            if rng.chance(0.9) {
                // An increment lands on one random part.
                let k = &subs[rng.below(parts as u64) as usize];
                load[node_of(k)] += 1;
                served += 1;
            } else if !cached_reads || now_ms >= cache_until_ms {
                // A read sums every part.
                for k in &subs {
                    load[node_of(k)] += 1;
                    served += 1;
                }
                cache_until_ms = now_ms + 100;
            }
        } else {
            let k = format!("key:{}", rng.below(100_000));
            load[node_of(&k)] += 1;
            served += 1;
        }
    }
    let mean = served as f64 / nodes as f64;
    SplitRow {
        parts,
        cached_reads,
        max_over_mean: *load.iter().max().unwrap() as f64 / mean,
        amplification: served as f64 / requests as f64,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn space_saving_finds_the_heavy_hitter() {
        let mut s = SpaceSaving::new(16);
        let mut rng = SplitMix64::new(9);
        for i in 0..20_000u64 {
            if i % 4 == 0 {
                s.observe("celebrity");
            } else {
                s.observe(&format!("k{}", rng.below(5_000)));
            }
        }
        let hot = s.hot(0.05);
        assert_eq!(hot.len(), 1, "{hot:?}");
        assert_eq!(hot[0].0, "celebrity");
        assert!(hot[0].1 <= 5_000 && hot[0].1 > 4_500, "{hot:?}");
    }

    #[test]
    fn splitting_spreads_the_load_and_costs_reads() {
        let one = split_hot_key(50_000, 0.3, 8, 64, 1, false, 3);
        let many = split_hot_key(50_000, 0.3, 8, 64, 64, false, 3);
        let cached = split_hot_key(50_000, 0.3, 8, 64, 64, true, 3);
        assert!(one.max_over_mean > 2.5, "{one:?}");
        assert!(many.max_over_mean < 1.1, "{many:?}");
        assert!(cached.max_over_mean < 1.1, "{cached:?}");
        assert_eq!(one.amplification, 1.0);
        assert!(many.amplification > 2.5, "{many:?}");
        assert!(cached.amplification < 1.1, "{cached:?}");
        let subs = spread_sub_keys("celebrity", 16, 64);
        let parts: std::collections::BTreeSet<u32> =
            subs.iter().map(|k| partition_of(k, 64)).collect();
        assert_eq!(parts.len(), 16);
    }
}
