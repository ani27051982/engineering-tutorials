//! L2: the shared distributed cache (a simulated memcached or Redis
//! cluster), partitioned with consistent hashing and replicated.
//!
//! * **Partitioning.** Each node owns `vnodes` points on a 64-bit hash
//!   ring; a key belongs to the first node clockwise from its hash.
//!   Adding a node moves only the keys between its points and their
//!   predecessors (about `1 / (n + 1)` of them), against most of them for
//!   `hash mod n` ([`Ring::moved_fraction`]).
//! * **Replicas.** A key is written to the first `replicas` *distinct*
//!   nodes clockwise (virtual nodes of the same machine are skipped, see
//!   `regression_ring_owners_repeat_a_node`). Reads go to the first owner
//!   and fall back to the next one when it is down or misses; a hit on a
//!   later owner is written back to the earlier one (read repair) with the
//!   expiry it has, not with a new TTL.
//! * **Failures.** A node that dies is not known to be dead at once: until
//!   the client's failure detector notices (`detect_ms`), every request to
//!   it waits out a timeout. After that the client skips it, and its keys
//!   are served by the next owners on the ring. A node that comes back is
//!   flushed (empty), because it missed every write made while it was away
//!   (`regression_l2_node_rejoins_with_stale_data`), and the nodes that
//!   stood in for it drop the keys that go back to it: they get no more
//!   writes of them, so in a second outage they would serve old versions
//!   (`regression_l2_stand_in_serves_an_old_version_in_the_next_outage`).
//! * **Versions.** A set with an older version than the entry held is
//!   refused, so a slow cache fill that read the database before a write
//!   cannot overwrite the writer's newer value. This works while an owner
//!   still holds the newer value: L2 keeps no floors, so if the newer entry
//!   is evicted, or lost with its nodes, while that slow fill runs, the old
//!   version is stored for up to the L2 TTL. A lease (a token handed out on
//!   the miss and cancelled by the write) would close that window.
//! * **Hot keys.** All reads of one key go to one node (its first owner):
//!   the per-node request counters show the skew, and the L1 in front of
//!   L2 is what flattens it.
//!
//! "Network" here is a method call; the simulation in [`crate::sim`] adds
//! the round-trip and timeout latencies, and counts every node request.
//!
//! Author: Animesh Kumar Dubey

use crate::l1::Entry;
use crate::lru::Lru;
use crate::rng::{mix, SplitMix64};
use std::collections::BTreeMap;

/// A consistent-hash ring of virtual nodes.
#[derive(Debug, Clone)]
pub struct Ring {
    vnodes: usize,
    points: BTreeMap<u64, usize>,
}

/// Where a key lands on the ring.
pub fn key_hash(key: u64) -> u64 {
    mix(key.wrapping_mul(0x9E37_79B9_7F4A_7C15) ^ 0x6A09_E667_F3BC_C909)
}

fn point_hash(node: usize, i: usize) -> u64 {
    mix(((node as u64) << 32) ^ i as u64 ^ 0xBB67_AE85_84CA_A73B)
}

impl Ring {
    /// An empty ring with `vnodes` points per node.
    pub fn new(vnodes: usize) -> Self {
        Ring {
            vnodes: vnodes.max(1),
            points: BTreeMap::new(),
        }
    }

    /// A ring with nodes `0..n`.
    pub fn with_nodes(n: usize, vnodes: usize) -> Self {
        let mut r = Ring::new(vnodes);
        for node in 0..n {
            r.add(node);
        }
        r
    }

    /// Add a node's points.
    pub fn add(&mut self, node: usize) {
        for i in 0..self.vnodes {
            self.points.insert(point_hash(node, i), node);
        }
    }

    /// Remove a node's points.
    pub fn remove(&mut self, node: usize) {
        self.points.retain(|_, n| *n != node);
    }

    /// Distinct nodes on the ring, sorted.
    pub fn nodes(&self) -> Vec<usize> {
        let mut v: Vec<usize> = self.points.values().copied().collect();
        v.sort_unstable();
        v.dedup();
        v
    }

    /// The first `r` distinct nodes clockwise from the key's hash for which
    /// `usable` is true.
    pub fn owners_where(&self, key: u64, r: usize, usable: impl Fn(usize) -> bool) -> Vec<usize> {
        let h = key_hash(key);
        let mut out = Vec::with_capacity(r);
        for (_, &n) in self.points.range(h..).chain(self.points.range(..h)) {
            if out.len() == r {
                break;
            }
            if usable(n) && !out.contains(&n) {
                out.push(n);
            }
        }
        out
    }

    /// The first `r` distinct nodes clockwise from the key's hash.
    pub fn owners(&self, key: u64, r: usize) -> Vec<usize> {
        self.owners_where(key, r, |_| true)
    }

    /// The first owner.
    pub fn primary(&self, key: u64) -> Option<usize> {
        self.owners(key, 1).first().copied()
    }

    /// Share of `keys` whose primary owner differs between two rings.
    pub fn moved_fraction(before: &Ring, after: &Ring, keys: impl Iterator<Item = u64>) -> f64 {
        let (mut moved, mut n) = (0u64, 0u64);
        for k in keys {
            n += 1;
            if before.primary(k) != after.primary(k) {
                moved += 1;
            }
        }
        moved as f64 / n.max(1) as f64
    }
}

/// Settings of the L2 cluster.
#[derive(Debug, Clone)]
pub struct L2Config {
    /// Cache nodes.
    pub nodes: usize,
    /// Entries per node.
    pub capacity_per_node: usize,
    /// Copies of each key (1 = no replication).
    pub replicas: usize,
    /// Virtual nodes per node on the ring.
    pub vnodes: usize,
    /// TTL of a value.
    pub ttl_ms: u64,
    /// TTL of a negative entry (0: negative results are not cached in L2).
    pub negative_ttl_ms: u64,
    /// TTL jitter (0.1 = +-10%).
    pub jitter: f64,
    /// Refuse older versions.
    pub versioned: bool,
    /// How long the client keeps sending to a dead node before its failure
    /// detector marks it down.
    pub detect_ms: u64,
    /// Flush a node's contents when it comes back.
    pub flush_on_recover: bool,
    /// Seed for the TTL jitter.
    pub seed: u64,
}

impl Default for L2Config {
    fn default() -> Self {
        L2Config {
            nodes: 6,
            capacity_per_node: 40_000,
            replicas: 2,
            vnodes: 128,
            ttl_ms: 300_000,
            negative_ttl_ms: 30_000,
            jitter: 0.1,
            versioned: true,
            detect_ms: 500,
            flush_on_recover: true,
            seed: 2,
        }
    }
}

/// Counters of one node.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct NodeStats {
    /// Requests that reached the node (gets and sets).
    pub requests: u64,
    /// Gets that found a live entry (values and negative entries).
    pub hits: u64,
    /// Gets that found nothing.
    pub misses: u64,
    /// Sets stored.
    pub sets: u64,
    /// Sets refused as older than the entry held.
    pub rejected_older: u64,
    /// Entries evicted for capacity.
    pub evictions: u64,
    /// Requests sent while the node was dead (each waited for a timeout).
    pub timeouts: u64,
}

#[derive(Debug, Clone)]
struct Node<V> {
    up: bool,
    failed_at_us: Option<u64>,
    store: Lru<Entry<V>>,
    stats: NodeStats,
}

/// The result of a read.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct L2Read<V> {
    /// `Some((version, value))` on a hit (`value == None`: a negative entry).
    pub found: Option<(u64, Option<V>)>,
    /// Node that answered the hit.
    pub node: Option<usize>,
    /// Network requests made (including timed-out ones and read repair).
    pub requests: u32,
    /// Requests that went to a dead node and timed out.
    pub timeouts: u32,
    /// Successful round trips (the latency of each is one RTT).
    pub round_trips: u32,
}

/// The result of a write to every owner.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct L2Write {
    /// Network requests made.
    pub requests: u32,
    /// Owners that stored the value.
    pub stored: u32,
    /// Owners that refused it as older.
    pub rejected_older: u32,
}

/// The cluster as its clients see it.
#[derive(Debug, Clone)]
pub struct L2Cluster<V> {
    cfg: L2Config,
    ring: Ring,
    nodes: Vec<Node<V>>,
    rng: SplitMix64,
}

impl<V: Clone> L2Cluster<V> {
    /// A cluster of `cfg.nodes` empty nodes.
    pub fn new(cfg: L2Config) -> Self {
        let ring = Ring::with_nodes(cfg.nodes, cfg.vnodes);
        let nodes = (0..cfg.nodes)
            .map(|_| Node {
                up: true,
                failed_at_us: None,
                store: Lru::new(cfg.capacity_per_node),
                stats: NodeStats::default(),
            })
            .collect();
        L2Cluster {
            rng: SplitMix64::new(cfg.seed),
            cfg,
            ring,
            nodes,
        }
    }

    /// The settings.
    pub fn config(&self) -> &L2Config {
        &self.cfg
    }

    /// The ring.
    pub fn ring(&self) -> &Ring {
        &self.ring
    }

    /// Number of nodes (up or down).
    pub fn node_count(&self) -> usize {
        self.nodes.len()
    }

    /// Is the node up?
    pub fn is_up(&self, node: usize) -> bool {
        self.nodes[node].up
    }

    /// Counters of one node.
    pub fn node_stats(&self, node: usize) -> &NodeStats {
        &self.nodes[node].stats
    }

    /// Entries held by one node.
    pub fn node_len(&self, node: usize) -> usize {
        self.nodes[node].store.len()
    }

    /// Network requests made to every node.
    pub fn total_requests(&self) -> u64 {
        self.nodes.iter().map(|n| n.stats.requests).sum()
    }

    /// True if the client's failure detector has noticed that `node` is down.
    fn known_down(&self, node: usize, now_us: u64) -> bool {
        match self.nodes[node].failed_at_us {
            Some(t) => now_us >= t + self.cfg.detect_ms * 1000,
            None => false,
        }
    }

    /// The owners the client would use for `key` at `now_us`: the first
    /// `replicas` nodes clockwise that it does not know to be down.
    pub fn live_owners(&self, key: u64, now_us: u64) -> Vec<usize> {
        self.ring
            .owners_where(key, self.cfg.replicas, |n| !self.known_down(n, now_us))
    }

    /// The entry a node holds for `key`, without touching it.
    pub fn peek(&self, node: usize, key: u64) -> Option<&Entry<V>> {
        self.nodes[node].store.peek(key)
    }

    fn ttl_us(&mut self, negative: bool) -> u64 {
        let base = if negative {
            self.cfg.negative_ttl_ms
        } else {
            self.cfg.ttl_ms
        } as f64
            * 1000.0;
        let f = if self.cfg.jitter > 0.0 {
            1.0 + self.cfg.jitter * (2.0 * self.rng.next_f64() - 1.0)
        } else {
            1.0
        };
        (base * f) as u64
    }

    fn node_get(&mut self, n: usize, key: u64, now_us: u64) -> Option<(u64, Option<V>)> {
        let node = &mut self.nodes[n];
        node.stats.requests += 1;
        let live = match node.store.get(key) {
            Some(e) if e.expires_us > now_us => Some((e.version, e.value.clone())),
            Some(_) => {
                node.store.remove(key);
                None
            }
            None => None,
        };
        if live.is_some() {
            node.stats.hits += 1;
        } else {
            node.stats.misses += 1;
        }
        live
    }

    fn node_set(
        &mut self,
        n: usize,
        key: u64,
        version: u64,
        value: Option<V>,
        size: u32,
        now_us: u64,
    ) -> bool {
        let expires_us = now_us + self.ttl_us(value.is_none());
        let entry = Entry {
            version,
            value,
            expires_us,
            size,
        };
        self.node_store(n, key, entry, now_us)
    }

    fn node_store(&mut self, n: usize, key: u64, entry: Entry<V>, now_us: u64) -> bool {
        let versioned = self.cfg.versioned;
        let node = &mut self.nodes[n];
        node.stats.requests += 1;
        if versioned {
            if let Some(e) = node.store.peek(key) {
                if e.version > entry.version && e.expires_us > now_us {
                    node.stats.rejected_older += 1;
                    return false;
                }
            }
        }
        if node.store.insert(key, entry).is_some() {
            node.stats.evictions += 1;
        }
        node.stats.sets += 1;
        true
    }

    /// Read `key`: the first live owner, then the next on a miss or a
    /// timeout. A hit on a later owner is written back to the owners before
    /// it that missed (read repair). The copy keeps the expiry of the entry
    /// found: with a new TTL on every repair an entry could outlive its TTL.
    pub fn get(&mut self, key: u64, now_us: u64) -> L2Read<V> {
        let owners = self.live_owners(key, now_us);
        let mut r = L2Read {
            found: None,
            node: None,
            requests: 0,
            timeouts: 0,
            round_trips: 0,
        };
        let mut missed = Vec::new();
        for n in owners {
            r.requests += 1;
            if !self.nodes[n].up {
                // Dead but not yet detected: the request times out.
                self.nodes[n].stats.timeouts += 1;
                r.timeouts += 1;
                continue;
            }
            r.round_trips += 1;
            match self.node_get(n, key, now_us) {
                Some(found) => {
                    if let Some(entry) = self.nodes[n].store.peek(key).cloned() {
                        for m in missed.drain(..) {
                            self.node_store(m, key, entry.clone(), now_us);
                            r.requests += 1;
                        }
                    }
                    r.found = Some(found);
                    r.node = Some(n);
                    return r;
                }
                None => missed.push(n),
            }
        }
        r
    }

    /// Write `key` to every live owner (a cache fill after a database read,
    /// or the write path's update). Negative entries are skipped when
    /// `negative_ttl_ms` is 0.
    pub fn set(
        &mut self,
        key: u64,
        version: u64,
        value: Option<V>,
        size: u32,
        now_us: u64,
    ) -> L2Write {
        let mut w = L2Write::default();
        if value.is_none() && self.cfg.negative_ttl_ms == 0 {
            return w;
        }
        for n in self.live_owners(key, now_us) {
            w.requests += 1;
            if !self.nodes[n].up {
                self.nodes[n].stats.timeouts += 1;
                continue;
            }
            if self.node_set(n, key, version, value.clone(), size, now_us) {
                w.stored += 1;
            } else {
                w.rejected_older += 1;
            }
        }
        w
    }

    /// Delete `key` from every live owner.
    pub fn delete(&mut self, key: u64, now_us: u64) -> u32 {
        let mut requests = 0;
        for n in self.live_owners(key, now_us) {
            requests += 1;
            if self.nodes[n].up {
                self.nodes[n].stats.requests += 1;
                self.nodes[n].store.remove(key);
            }
        }
        requests
    }

    /// Kill a node at `now_us` (its process is gone; clients notice after
    /// `detect_ms`).
    pub fn fail(&mut self, node: usize, now_us: u64) {
        let n = &mut self.nodes[node];
        n.up = false;
        n.failed_at_us = Some(now_us);
    }

    /// Bring a node back at `now_us`. With `flush_on_recover` it comes back
    /// empty, and the nodes that stood in for it drop the keys they no
    /// longer own.
    pub fn recover(&mut self, node: usize, now_us: u64) {
        let flush = self.cfg.flush_on_recover;
        let n = &mut self.nodes[node];
        n.up = true;
        n.failed_at_us = None;
        if flush {
            n.store.clear();
            self.drop_unowned(now_us);
        }
    }

    /// Every node that is up drops the keys whose reads and writes no longer
    /// go to it. A copy left behind gets no more updates, and would be served
    /// as if it were fresh when the node owns the key again.
    fn drop_unowned(&mut self, now_us: u64) {
        for n in 0..self.nodes.len() {
            if !self.nodes[n].up {
                continue;
            }
            for key in self.nodes[n].store.keys() {
                if !self.live_owners(key, now_us).contains(&n) {
                    self.nodes[n].store.remove(key);
                }
            }
        }
    }

    /// Add a new, empty node to the ring at `now_us`; returns its id. The
    /// old owners drop the keys that move to it.
    pub fn add_node(&mut self, now_us: u64) -> usize {
        let id = self.nodes.len();
        self.nodes.push(Node {
            up: true,
            failed_at_us: None,
            store: Lru::new(self.cfg.capacity_per_node),
            stats: NodeStats::default(),
        });
        self.ring.add(id);
        self.drop_unowned(now_us);
        id
    }

    /// The busiest node's share of all node requests, in percent.
    pub fn hottest_node_share_pct(&self) -> f64 {
        let total = self.total_requests().max(1) as f64;
        let max = self
            .nodes
            .iter()
            .map(|n| n.stats.requests)
            .max()
            .unwrap_or(0) as f64;
        100.0 * max / total
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cluster(replicas: usize) -> L2Cluster<u32> {
        L2Cluster::new(L2Config {
            nodes: 4,
            capacity_per_node: 1000,
            replicas,
            jitter: 0.0,
            ..L2Config::default()
        })
    }

    #[test]
    fn owners_are_distinct_and_stable() {
        let r = Ring::with_nodes(6, 128);
        for k in 0..2_000 {
            let o = r.owners(k, 3);
            assert_eq!(o.len(), 3);
            assert!(o[0] != o[1] && o[1] != o[2] && o[0] != o[2], "{o:?}");
            assert_eq!(o, Ring::with_nodes(6, 128).owners(k, 3));
        }
        assert_eq!(r.owners(1, 10).len(), 6, "never more owners than nodes");
        assert_eq!(r.nodes(), vec![0, 1, 2, 3, 4, 5]);
    }

    #[test]
    fn keys_spread_evenly_and_adding_a_node_moves_about_one_seventh() {
        let r = Ring::with_nodes(6, 128);
        let mut count = [0u32; 6];
        for k in 0..60_000 {
            count[r.primary(k).unwrap()] += 1;
        }
        for c in count {
            assert!((8_000..12_000).contains(&c), "{count:?}");
        }
        let mut seven = r.clone();
        seven.add(6);
        let moved = Ring::moved_fraction(&r, &seven, 0..60_000);
        assert!((0.11..0.18).contains(&moved), "{moved}");
        let mut five = r.clone();
        five.remove(5);
        let moved = Ring::moved_fraction(&r, &five, 0..60_000);
        assert!((0.12..0.21).contains(&moved), "{moved}");
    }

    #[test]
    fn set_get_versions_and_read_repair() {
        let mut c = cluster(2);
        let w = c.set(9, 2, Some(20), 4, 0);
        assert_eq!((w.requests, w.stored), (2, 2));
        let r = c.get(9, 1);
        assert_eq!(
            (r.found, r.requests, r.round_trips),
            (Some((2, Some(20))), 1, 1)
        );
        let w = c.set(9, 1, Some(10), 4, 2);
        assert_eq!(w.rejected_older, 2, "older fill refused on both owners");
        // The first owner loses the key: the read falls back and repairs it.
        let owners = c.live_owners(9, 3);
        c.nodes[owners[0]].store.remove(9);
        let r = c.get(9, 3);
        assert_eq!(
            (r.found, r.node, r.requests),
            (Some((2, Some(20))), Some(owners[1]), 3)
        );
        assert!(c.peek(owners[0], 9).is_some(), "read repair");
        assert_eq!(c.delete(9, 4), 2);
        assert_eq!(c.get(9, 5).found, None);
    }

    #[test]
    fn a_dead_node_times_out_until_detected_then_is_skipped() {
        let mut c = cluster(2);
        c.set(5, 1, Some(1), 4, 0);
        let owners = c.live_owners(5, 0);
        c.fail(owners[0], 1_000);
        // Before detection (500 ms): one timeout, then the replica answers.
        let r = c.get(5, 2_000);
        assert_eq!(
            (r.timeouts, r.round_trips, r.found),
            (1, 1, Some((1, Some(1))))
        );
        // After detection the dead node is skipped.
        let r = c.get(5, 600_000);
        assert_eq!((r.timeouts, r.requests, r.node), (0, 1, Some(owners[1])));
        assert_eq!(c.live_owners(5, 600_000)[0], owners[1]);
        c.recover(owners[0], 700_000);
        assert!(c.is_up(owners[0]));
        assert_eq!(c.node_len(owners[0]), 0, "flushed on recover");
    }

    #[test]
    fn single_copy_keys_miss_while_their_node_is_down() {
        let mut c = cluster(1);
        c.set(5, 1, Some(1), 4, 0);
        let owner = c.live_owners(5, 0)[0];
        c.fail(owner, 0);
        let r = c.get(5, 1);
        assert_eq!((r.found, r.timeouts), (None, 1));
        let r = c.get(5, 600_000);
        assert_eq!(r.found, None, "the next node is cold");
        assert_ne!(r.node, Some(owner));
        assert_eq!(c.node_stats(owner).timeouts, 1);
    }

    #[test]
    fn ttl_and_negative_entries() {
        let mut c = cluster(1);
        c.set(1, 0, None, 0, 0);
        assert_eq!(c.get(1, 1).found, Some((0, None)));
        assert_eq!(c.get(1, 30_000_000).found, None, "negative TTL 30 s");
        let mut off: L2Cluster<u32> = L2Cluster::new(L2Config {
            negative_ttl_ms: 0,
            ..L2Config::default()
        });
        assert_eq!(off.set(1, 0, None, 0, 0).requests, 0);
    }
}
