//! Partitioning: which nodes hold which keys.
//!
//! A consistent-hash ring with virtual nodes, and Cassandra's
//! NetworkTopologyStrategy for placement: walking clockwise from the key's
//! hash, take distinct nodes until each region has its replication factor
//! (`rf = [3, 2]` puts three copies in us-east and two in eu-west). The
//! first replicas found are the key's *home* replicas; the rest of the walk
//! (the *preference list*) is where a sloppy quorum finds fallbacks.
//!
//! Adding a node takes over only the ranges just before its tokens, so only
//! the keys whose replica set changes move ([`Ring::moved`]), about
//! `rf / nodes` of them per region instead of nearly all with `hash mod n`.
//! [`load_by_node`] measures skew: how much of a Zipf workload the busiest
//! node serves, and how splitting one hot key spreads it.
//!
//! Author: Animesh Kumar Dubey

use crate::rng::{hash_str, mix};
use crate::version::NodeId;

/// A token ring over nodes in several regions.
#[derive(Debug, Clone)]
pub struct Ring {
    tokens: Vec<(u64, NodeId)>,
    region_of: Vec<usize>,
    rf: Vec<usize>,
    vnodes: usize,
}

/// A node's tokens depend only on its id, so adding a node never moves the
/// tokens of the others.
fn token(node: NodeId, v: usize) -> u64 {
    mix(0xC0FF_EE00_0000_0000 ^ ((node as u64) << 24) ^ v as u64)
}

impl Ring {
    /// A ring of `region_of.len()` nodes (node `i` lives in region
    /// `region_of[i]`), `vnodes` tokens each, `rf[r]` copies in region `r`.
    pub fn new(region_of: Vec<usize>, rf: Vec<usize>, vnodes: usize) -> Self {
        assert!(vnodes > 0, "vnodes");
        let mut r = Ring {
            tokens: Vec::new(),
            region_of: Vec::new(),
            rf,
            vnodes,
        };
        for reg in region_of {
            r.add_node(reg);
        }
        r
    }

    /// Add a node in `region`; returns its id.
    pub fn add_node(&mut self, region: usize) -> NodeId {
        let id = self.region_of.len();
        self.region_of.push(region);
        for v in 0..self.vnodes {
            self.tokens.push((token(id, v), id));
        }
        self.tokens.sort_unstable();
        id
    }

    /// Number of nodes.
    pub fn nodes(&self) -> usize {
        self.region_of.len()
    }

    /// The region of `node`.
    pub fn region(&self, node: NodeId) -> usize {
        self.region_of[node]
    }

    /// The replication factor per region, capped by the nodes that region has.
    pub fn rf(&self) -> Vec<usize> {
        (0..self.rf.len())
            .map(|r| self.rf[r].min(self.region_of.iter().filter(|&&x| x == r).count()))
            .collect()
    }

    /// Total copies of each key.
    pub fn n(&self) -> usize {
        self.rf().iter().sum()
    }

    fn walk(&self, key: &str) -> impl Iterator<Item = NodeId> + '_ {
        let h = hash_str(key);
        let start = self.tokens.partition_point(|&(t, _)| t < h);
        let n = self.tokens.len();
        (0..n).map(move |i| self.tokens[(start + i) % n].1)
    }

    /// Every node, distinct, in ring order from the key: the preference list.
    pub fn preference_list(&self, key: &str) -> Vec<NodeId> {
        let mut out = Vec::with_capacity(self.nodes());
        let mut seen = vec![false; self.nodes()];
        for node in self.walk(key) {
            if !seen[node] {
                seen[node] = true;
                out.push(node);
                if out.len() == self.nodes() {
                    break;
                }
            }
        }
        out
    }

    /// The key's home replicas: walking the ring, the first `rf[r]` distinct
    /// nodes of each region `r`, in walk order.
    pub fn replicas(&self, key: &str) -> Vec<NodeId> {
        let rf = self.rf();
        let mut count = vec![0; rf.len()];
        let mut out = Vec::with_capacity(self.n());
        for node in self.preference_list(key) {
            let r = self.region_of[node];
            if count[r] < rf[r] {
                count[r] += 1;
                out.push(node);
            }
        }
        out
    }

    /// Of `keys`, how many have a different replica set on `other` (a ring
    /// with nodes added or removed), and how many copies must be streamed to
    /// nodes that did not hold them.
    pub fn moved(&self, other: &Ring, keys: &[String]) -> (usize, usize) {
        let mut moved = 0;
        let mut copies = 0;
        for k in keys {
            let a = self.replicas(k);
            let b = other.replicas(k);
            let new: usize = b.iter().filter(|n| !a.contains(n)).count();
            if new > 0 || a.len() != b.len() {
                moved += 1;
            }
            copies += new;
        }
        (moved, copies)
    }
}

/// How much of a weighted workload each node serves as a replica: every
/// request for `key` (weight `w`) touches all of its replicas. Returns the
/// share per node, in percent of the total replica work.
pub fn load_by_node(ring: &Ring, keys: &[(String, f64)]) -> Vec<f64> {
    let mut load = vec![0.0; ring.nodes()];
    let mut total = 0.0;
    for (k, w) in keys {
        for n in ring.replicas(k) {
            load[n] += w;
            total += w;
        }
    }
    load.iter()
        .map(|l| 100.0 * l / total.max(f64::MIN_POSITIVE))
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn two_regions(a: usize, b: usize) -> Ring {
        let mut region_of = vec![0; a];
        region_of.extend(vec![1; b]);
        Ring::new(region_of, vec![3, 2], 16)
    }

    fn keys(n: usize) -> Vec<String> {
        (0..n).map(|i| format!("k{i}")).collect()
    }

    #[test]
    fn placement_takes_rf_per_region_distinct_nodes() {
        let r = two_regions(6, 6);
        for k in keys(500) {
            let reps = r.replicas(&k);
            assert_eq!(reps.len(), 5);
            let east = reps.iter().filter(|&&n| r.region(n) == 0).count();
            assert_eq!((east, 5 - east), (3, 2));
            let mut d = reps.clone();
            d.sort();
            d.dedup();
            assert_eq!(d.len(), 5, "distinct");
            // The preference list starts with every home replica's position.
            let pl = r.preference_list(&k);
            assert_eq!(pl.len(), 12);
            assert!(reps.iter().all(|n| pl.contains(n)));
        }
        // With 3 + 2 nodes every node holds every key.
        let small = two_regions(3, 2);
        let mut reps = small.replicas("anything");
        reps.sort();
        assert_eq!(reps, vec![0, 1, 2, 3, 4]);
        assert_eq!((small.n(), small.rf()), (5, vec![3, 2]));
    }

    #[test]
    fn adding_a_node_moves_a_fair_share_only_to_it() {
        let before = two_regions(6, 6);
        let mut after = before.clone();
        let new = after.add_node(0);
        let ks = keys(20_000);
        let (moved, copies) = before.moved(&after, &ks);
        // The new node takes about 3/7 of us-east's copies; every moved key
        // gains exactly one copy, on the new node.
        assert_eq!(moved, copies);
        let pct = 100.0 * moved as f64 / ks.len() as f64;
        assert!((30.0..55.0).contains(&pct), "{pct}");
        for k in ks.iter().take(2_000) {
            let gained: Vec<_> = after
                .replicas(k)
                .into_iter()
                .filter(|n| !before.replicas(k).contains(n))
                .collect();
            assert!(gained.is_empty() || gained == vec![new]);
        }
    }

    #[test]
    fn load_skew_is_measured_per_node() {
        let r = two_regions(6, 6);
        let even: Vec<(String, f64)> = keys(10_000).into_iter().map(|k| (k, 1.0)).collect();
        let load = load_by_node(&r, &even);
        let total: f64 = load.iter().sum();
        assert!((total - 100.0).abs() < 1e-9);
        let max = load.iter().cloned().fold(0.0, f64::max);
        assert!(max < 2.0 * 100.0 / 12.0, "{max}");
        // One key with as much weight as all the others makes its replicas hot.
        let mut hot = even.clone();
        hot.push(("hot".into(), 10_000.0));
        let load = load_by_node(&r, &hot);
        let max = load.iter().cloned().fold(0.0, f64::max);
        assert!(max > 12.0, "{max}");
    }
}
