//! Secondary indexes under partitioning: local (document-partitioned,
//! scatter-gather) against global (term-partitioned).
//!
//! The data is partitioned by user id. A query "users in Paris" is by a
//! different attribute, so the partitioning cannot route it.
//!
//! * **Local index** ([`LocalIndexStore`]): every partition indexes only its
//!   own users. A write touches one partition and updates its index in the
//!   same local transaction, so the index is never stale. A query must ask
//!   **every** partition and wait for the slowest (scatter-gather), so its
//!   latency is the maximum of `P` partition latencies and its p99 grows
//!   with `P`. (Elasticsearch shards and MongoDB secondary indexes on a
//!   sharded collection work this way, as do Cassandra's built-in
//!   secondary indexes.)
//! * **Global index** ([`GlobalIndexStore`]): the index itself is
//!   partitioned by the indexed value (city). A query asks one index
//!   partition. A write now touches the user's partition **and** up to two
//!   index partitions (old city, new city): either a distributed
//!   transaction on every write, or, as here and in DynamoDB's global
//!   secondary indexes, an asynchronous update, so a query right after a
//!   write can miss it.
//!
//! Author: Animesh Kumar Dubey

use crate::cluster::partition_of;
use crate::rng::SplitMix64;
use std::collections::{BTreeMap, BTreeSet, VecDeque};

/// The latency of one partition answering one request, in microseconds:
/// 1 ms plus an exponential tail (mean 0.5 ms), and 1 time in 100 a 50 ms
/// stall (a GC pause, a compaction, a noisy neighbour).
pub fn partition_latency_us(rng: &mut SplitMix64) -> u64 {
    let base = 1_000 + rng.exp(500.0) as u64;
    if rng.chance(0.01) {
        base + 50_000
    } else {
        base
    }
}

/// Every partition indexes its own rows.
#[derive(Debug, Clone)]
pub struct LocalIndexStore {
    data: Vec<BTreeMap<String, String>>,
    index: Vec<BTreeMap<String, BTreeSet<String>>>,
    /// Partitions touched by writes.
    pub write_partitions: u64,
    /// Partitions asked by queries.
    pub query_partitions: u64,
}

impl LocalIndexStore {
    /// `partitions` empty partitions.
    pub fn new(partitions: usize) -> Self {
        LocalIndexStore {
            data: vec![BTreeMap::new(); partitions],
            index: vec![BTreeMap::new(); partitions],
            write_partitions: 0,
            query_partitions: 0,
        }
    }

    /// Set a user's city: one partition, data and index together.
    pub fn put(&mut self, user: &str, city: &str) {
        let p = partition_of(user, self.data.len() as u32) as usize;
        self.write_partitions += 1;
        if let Some(old) = self.data[p].insert(user.to_string(), city.to_string()) {
            if let Some(s) = self.index[p].get_mut(&old) {
                s.remove(user);
            }
        }
        self.index[p]
            .entry(city.to_string())
            .or_default()
            .insert(user.to_string());
    }

    /// Users in `city`: ask every partition and merge.
    pub fn query(&mut self, city: &str) -> BTreeSet<String> {
        self.query_partitions += self.data.len() as u64;
        self.index
            .iter()
            .filter_map(|i| i.get(city))
            .flatten()
            .cloned()
            .collect()
    }
}

/// The index is partitioned by city and updated asynchronously.
#[derive(Debug, Clone)]
pub struct GlobalIndexStore {
    data: Vec<BTreeMap<String, String>>,
    index: Vec<BTreeMap<String, BTreeSet<String>>>,
    /// Index updates not yet applied: (due time, user, old city, new city).
    pending: VecDeque<(u64, String, Option<String>, String)>,
    /// Delay before an index update is applied.
    pub lag_ms: u64,
    /// Index buckets per city (1 = plain term partitioning; more spreads a
    /// hot city over several index partitions, and a query asks them all).
    pub buckets: u32,
    /// Partitions touched by writes (data plus index).
    pub write_partitions: u64,
    /// Partitions asked by queries.
    pub query_partitions: u64,
}

impl GlobalIndexStore {
    /// `partitions` partitions; index updates land `lag_ms` after the write.
    pub fn new(partitions: usize, lag_ms: u64, buckets: u32) -> Self {
        GlobalIndexStore {
            data: vec![BTreeMap::new(); partitions],
            index: vec![BTreeMap::new(); partitions],
            pending: VecDeque::new(),
            lag_ms,
            buckets: buckets.max(1),
            write_partitions: 0,
            query_partitions: 0,
        }
    }

    fn index_partition(&self, city: &str, user: &str) -> usize {
        let bucket = partition_of(user, self.buckets);
        partition_of(&format!("{city}#{bucket}"), self.index.len() as u32) as usize
    }

    /// Set a user's city at time `now_ms`. The data partition is written at
    /// once; the index partitions of the old and the new city later.
    pub fn put(&mut self, user: &str, city: &str, now_ms: u64) {
        self.apply_due(now_ms);
        let p = partition_of(user, self.data.len() as u32) as usize;
        let old = self.data[p].insert(user.to_string(), city.to_string());
        // One data partition, plus the index partitions of both cities.
        let mut index_parts = BTreeSet::from([self.index_partition(city, user)]);
        if let Some(o) = &old {
            index_parts.insert(self.index_partition(o, user));
        }
        self.write_partitions += 1 + index_parts.len() as u64;
        self.pending.push_back((
            now_ms + self.lag_ms,
            user.to_string(),
            old,
            city.to_string(),
        ));
        self.apply_due(now_ms);
    }

    /// Apply index updates due by `now_ms`.
    pub fn apply_due(&mut self, now_ms: u64) {
        while self.pending.front().is_some_and(|(t, ..)| *t <= now_ms) {
            let (_, user, old, new) = self.pending.pop_front().unwrap();
            if let Some(o) = old {
                let ip = self.index_partition(&o, &user);
                if let Some(s) = self.index[ip].get_mut(&o) {
                    s.remove(&user);
                }
            }
            let ip = self.index_partition(&new, &user);
            self.index[ip].entry(new).or_default().insert(user);
        }
    }

    /// Users in `city` at `now_ms`: ask the city's index partition(s).
    pub fn query(&mut self, city: &str, now_ms: u64) -> BTreeSet<String> {
        self.apply_due(now_ms);
        let parts: BTreeSet<usize> = (0..self.buckets)
            .map(|b| partition_of(&format!("{city}#{b}"), self.index.len() as u32) as usize)
            .collect();
        self.query_partitions += parts.len() as u64;
        parts
            .iter()
            .filter_map(|&ip| self.index[ip].get(city))
            .flatten()
            .cloned()
            .collect()
    }

    /// Index entries per index partition (to see a hot city's partition).
    pub fn entries_per_partition(&self) -> Vec<usize> {
        self.index
            .iter()
            .map(|i| i.values().map(|s| s.len()).sum())
            .collect()
    }
}

/// p50, p95 and p99 (microseconds) of a scatter-gather over `fanout`
/// partitions, from `queries` samples: each query waits for its slowest
/// partition.
pub fn scatter_gather_latency(fanout: usize, queries: usize, seed: u64) -> (u64, u64, u64) {
    let mut rng = SplitMix64::new(seed);
    let mut v: Vec<u64> = (0..queries)
        .map(|_| {
            (0..fanout)
                .map(|_| partition_latency_us(&mut rng))
                .max()
                .unwrap_or(0)
        })
        .collect();
    v.sort_unstable();
    let q = |f: f64| v[((v.len() as f64 * f) as usize).min(v.len() - 1)];
    (q(0.50), q(0.95), q(0.99))
}

/// Probability that at least one of `fanout` partitions stalls, if each
/// stalls with probability `p`: `1 - (1 - p)^fanout` (by repeated
/// multiplication, so the result is the same on every machine).
pub fn any_slow(p: f64, fanout: u32) -> f64 {
    let mut none = 1.0;
    for _ in 0..fanout {
        none *= 1.0 - p;
    }
    1.0 - none
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn local_index_is_exact_and_asks_every_partition() {
        let mut s = LocalIndexStore::new(16);
        for i in 0..100 {
            s.put(&format!("u{i}"), if i % 2 == 0 { "paris" } else { "oslo" });
        }
        s.put("u0", "oslo");
        let r = s.query("paris");
        assert_eq!(r.len(), 49);
        assert!(!r.contains("u0"));
        assert_eq!(s.query_partitions, 16);
        assert_eq!(s.write_partitions, 101);
    }

    #[test]
    fn global_index_asks_one_partition_but_lags() {
        let mut s = GlobalIndexStore::new(16, 50, 1);
        s.put("u1", "paris", 0);
        assert!(
            s.query("paris", 10).is_empty(),
            "stale: the update lands at 50 ms"
        );
        assert_eq!(s.query("paris", 50).len(), 1);
        s.put("u1", "oslo", 100);
        assert_eq!(
            s.query("paris", 120).len(),
            1,
            "still listed in the old city"
        );
        assert!(s.query("paris", 150).is_empty());
        assert_eq!(s.query_partitions, 4);
        assert!(s.write_partitions >= 4);
    }

    #[test]
    fn scatter_gather_tail_grows_with_fanout() {
        let (_, _, p99_1) = scatter_gather_latency(1, 20_000, 1);
        let (p50_64, _, p99_64) = scatter_gather_latency(64, 20_000, 1);
        assert!(p99_1 < 10_000, "{p99_1}");
        assert!(p99_64 > 50_000, "{p99_64}");
        assert!(p50_64 > 2_000);
        assert!((any_slow(0.01, 64) - 0.474).abs() < 0.001);
    }
}
