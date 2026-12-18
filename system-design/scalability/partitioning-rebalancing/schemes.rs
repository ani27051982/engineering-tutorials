//! Six ways to decide which node owns a key, compared on one workload.
//!
//! | Scheme | Owner of a key | Lookup cost | Routing metadata |
//! |---|---|---|---|
//! | [`ModN`] | `hash(key) mod N` | 1 hash | none |
//! | [`Ring`] | first ring point clockwise of `hash(key)` | 1 hash + binary search over `N x vnodes` points | `N x vnodes` points |
//! | [`Rendezvous`] | node with the highest `score(key, node)` (HRW) | `N` hashes | the node list |
//! | [`Jump`] | Lamping and Veach's jump consistent hash | about `ln N` steps | the node list (buckets `0..N`) |
//! | [`FixedPartitions`] | `hash(key) mod P` gives a partition, a table gives its node | 1 hash + 1 table read | `P` entries |
//! | [`crate::range::RangeTable`] | the range that holds the key, in key order | binary search over ranges | one entry per range |
//!
//! Every scheme here implements [`Scheme`]; [`compare`] builds each for 4
//! nodes and for 5 (a node added) and for 4 again with a middle node removed,
//! and counts what moved. The cost of a lookup is counted in operations
//! (hashes and comparisons), not timed, so the numbers are the same on every
//! machine.
//!
//! Author: Animesh Kumar Dubey

use crate::range::RangeTable;
use crate::rng::{hash_str, mix};

/// A node's index in the cluster's node list.
pub type Node = usize;

/// A way to place keys on nodes.
pub trait Scheme {
    /// Short name for tables.
    fn name(&self) -> String;
    /// The node that owns `key`; `ops` counts the hashes and comparisons
    /// the lookup needed.
    fn owner(&self, key: &str, ops: &mut u64) -> Node;
    /// Entries of routing metadata a client must hold (ring points, table
    /// entries, ranges); 0 for schemes computed from the node list alone.
    fn metadata_entries(&self) -> usize;
}

/// `hash(key) mod N`: perfect spread, but changing `N` moves almost every
/// key: a key stays only if `h mod N == h mod N'`, so going from 4 to 5
/// nodes moves about 4 keys in 5, four times the minimum of 1 in 5.
#[derive(Debug, Clone)]
pub struct ModN {
    /// The live nodes (owner `i` is `nodes[i]`).
    pub nodes: Vec<Node>,
}

impl Scheme for ModN {
    fn name(&self) -> String {
        "hash mod N".into()
    }
    fn owner(&self, key: &str, ops: &mut u64) -> Node {
        *ops += 1;
        self.nodes[(hash_str(key) % self.nodes.len() as u64) as usize]
    }
    fn metadata_entries(&self) -> usize {
        0
    }
}

/// A consistent-hashing ring: each node is placed at `vnodes` points; a key
/// belongs to the first point at or after its hash (wrapping around).
#[derive(Debug, Clone)]
pub struct Ring {
    points: Vec<(u64, Node)>,
    vnodes: usize,
}

impl Ring {
    /// A ring of `nodes`, each at `vnodes` points.
    pub fn new(nodes: &[Node], vnodes: usize) -> Self {
        let mut points: Vec<(u64, Node)> = nodes
            .iter()
            .flat_map(|&n| (0..vnodes).map(move |v| (hash_str(&format!("node-{n}#{v}")), n)))
            .collect();
        points.sort_unstable();
        Ring { points, vnodes }
    }
}

impl Scheme for Ring {
    fn name(&self) -> String {
        if self.vnodes == 1 {
            "consistent hashing, 1 point per node".into()
        } else {
            format!("consistent hashing, {} vnodes", self.vnodes)
        }
    }
    fn owner(&self, key: &str, ops: &mut u64) -> Node {
        let h = hash_str(key);
        *ops += 1;
        // Binary search for the first point >= h, counting comparisons.
        let (mut lo, mut hi) = (0usize, self.points.len());
        while lo < hi {
            let mid = (lo + hi) / 2;
            *ops += 1;
            if self.points[mid].0 < h {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        self.points[lo % self.points.len()].1
    }
    fn metadata_entries(&self) -> usize {
        self.points.len()
    }
}

/// Rendezvous (highest random weight) hashing: every node gets a score for
/// the key and the highest wins. Removing a node moves only its keys, and
/// every other key keeps its winner; the price is `N` hashes per lookup.
#[derive(Debug, Clone)]
pub struct Rendezvous {
    /// The live nodes.
    pub nodes: Vec<Node>,
}

/// The rendezvous score of `node` for a key hash.
pub fn hrw_score(key_hash: u64, node: Node) -> u64 {
    mix(key_hash ^ mix(0x5EED_0000 + node as u64))
}

impl Scheme for Rendezvous {
    fn name(&self) -> String {
        "rendezvous (HRW)".into()
    }
    fn owner(&self, key: &str, ops: &mut u64) -> Node {
        let h = hash_str(key);
        *ops += 1;
        let mut best = (0u64, self.nodes[0]);
        for &n in &self.nodes {
            *ops += 1;
            let s = hrw_score(h, n);
            if s > best.0 || (s == best.0 && n < best.1) {
                best = (s, n);
            }
        }
        best.1
    }
    fn metadata_entries(&self) -> usize {
        0
    }
}

/// Jump consistent hash (Lamping and Veach, 2014): maps a 64-bit key to a
/// bucket in `0..n` with no memory and minimal movement when `n` grows by
/// one. Returns the bucket and the number of loop steps (about `ln n`).
///
/// Only `+ * /` on `f64` are used, so the result is the same everywhere.
pub fn jump_hash(mut key: u64, buckets: u32) -> (u32, u64) {
    assert!(buckets > 0, "jump_hash with no buckets");
    let (mut b, mut j): (i64, i64) = (-1, 0);
    let mut steps = 0;
    while j < buckets as i64 {
        steps += 1;
        b = j;
        key = key.wrapping_mul(2_862_933_555_777_941_757).wrapping_add(1);
        j = ((b + 1) as f64 * ((1u64 << 31) as f64 / ((key >> 33) + 1) as f64)) as i64;
    }
    (b as u32, steps)
}

/// Jump hash over a node list: bucket `i` is `nodes[i]`. Buckets can only
/// be added or removed at the end; removing a node from the middle shifts
/// every later bucket to a different node.
#[derive(Debug, Clone)]
pub struct Jump {
    /// The live nodes, in bucket order.
    pub nodes: Vec<Node>,
}

impl Scheme for Jump {
    fn name(&self) -> String {
        "jump consistent hash".into()
    }
    fn owner(&self, key: &str, ops: &mut u64) -> Node {
        let (b, steps) = jump_hash(hash_str(key), self.nodes.len() as u32);
        *ops += 1 + steps;
        self.nodes[b as usize]
    }
    fn metadata_entries(&self) -> usize {
        0
    }
}

/// A fixed number of partitions, many more than nodes (Riak, Elasticsearch
/// shards, Kafka partitions, Redis Cluster's 16,384 slots work this way):
/// `hash(key) mod P` never changes, only the partition-to-node table does,
/// and a rebalance moves whole partitions.
#[derive(Debug, Clone)]
pub struct FixedPartitions {
    /// `table[p]` is the node that owns partition `p`.
    pub table: Vec<Node>,
}

impl FixedPartitions {
    /// `partitions` partitions dealt round-robin over `nodes`.
    pub fn new(partitions: usize, nodes: &[Node]) -> Self {
        FixedPartitions {
            table: (0..partitions).map(|p| nodes[p % nodes.len()]).collect(),
        }
    }

    /// Partitions per node, indexed by node id up to the largest id.
    pub fn counts(&self) -> Vec<usize> {
        let max = self.table.iter().copied().max().unwrap_or(0);
        let mut c = vec![0; max + 1];
        for &n in &self.table {
            c[n] += 1;
        }
        c
    }

    /// Add `node`: take partitions one at a time from the node with the most
    /// until the new node has `P / N` (rounded down). Returns the partitions
    /// moved. Only whole partitions move, and only onto the new node.
    pub fn add_node(&mut self, node: Node) -> Vec<usize> {
        let nodes = self.nodes_with(node);
        let want = self.table.len() / nodes.len();
        let mut moved = Vec::new();
        while self.table.iter().filter(|&&n| n == node).count() < want {
            let counts = self.counts();
            // The most loaded node (lowest id on ties), and its highest partition.
            let donor = (0..counts.len())
                .filter(|&n| n != node)
                .max_by_key(|&n| (counts[n], usize::MAX - n))
                .expect("a donor");
            let p = (0..self.table.len())
                .rev()
                .find(|&p| self.table[p] == donor)
                .expect("donor has a partition");
            self.table[p] = node;
            moved.push(p);
        }
        moved
    }

    /// Remove `node`: give each of its partitions to the node with the
    /// fewest. Returns the partitions moved.
    pub fn remove_node(&mut self, node: Node) -> Vec<usize> {
        let mut moved = Vec::new();
        for p in 0..self.table.len() {
            if self.table[p] != node {
                continue;
            }
            let counts = self.counts();
            let to = (0..counts.len())
                .filter(|&n| n != node && counts[n] > 0)
                .min_by_key(|&n| (counts[n], n))
                .expect("another node");
            self.table[p] = to;
            moved.push(p);
        }
        moved
    }

    fn nodes_with(&self, extra: Node) -> Vec<Node> {
        let mut n: Vec<Node> = self.table.clone();
        n.push(extra);
        n.sort_unstable();
        n.dedup();
        n
    }
}

impl Scheme for FixedPartitions {
    fn name(&self) -> String {
        format!("fixed {} partitions", self.table.len())
    }
    fn owner(&self, key: &str, ops: &mut u64) -> Node {
        *ops += 2; // one hash, one table read
        self.table[(hash_str(key) % self.table.len() as u64) as usize]
    }
    fn metadata_entries(&self) -> usize {
        self.table.len()
    }
}

impl Scheme for RangeTable {
    fn name(&self) -> String {
        format!("range partitions, split at {} keys", self.max_keys)
    }
    fn owner(&self, key: &str, ops: &mut u64) -> Node {
        let (i, cmps) = self.find(key);
        *ops += cmps;
        self.ranges()[i].node
    }
    fn metadata_entries(&self) -> usize {
        self.ranges().len()
    }
}

/// One scheme's row in the comparison.
#[derive(Debug, Clone, PartialEq)]
pub struct SchemeRow {
    /// Scheme name.
    pub scheme: String,
    /// Percent of keys whose owner changed when node 4 was added to 0..3.
    pub moved_on_add_pct: f64,
    /// Percent of keys whose owner changed when node 2 was removed from 0..4.
    pub moved_on_remove_pct: f64,
    /// Most keys on one node divided by the mean, with 5 nodes.
    pub skew_max_over_mean: f64,
    /// Mean operations (hashes and comparisons) per lookup, 5 nodes.
    pub lookup_ops: f64,
    /// Routing entries a client holds, 5 nodes.
    pub metadata_entries: usize,
}

/// Percent of `keys` whose owner differs between two placements.
pub fn moved_pct(keys: &[String], before: &dyn Scheme, after: &dyn Scheme) -> f64 {
    let mut ops = 0;
    let moved = keys
        .iter()
        .filter(|k| before.owner(k, &mut ops) != after.owner(k, &mut ops))
        .count();
    100.0 * moved as f64 / keys.len() as f64
}

/// `(max / mean keys per node, mean ops per lookup)` over `nodes` nodes.
pub fn skew_and_cost(keys: &[String], s: &dyn Scheme, nodes: &[Node]) -> (f64, f64) {
    let mut ops = 0;
    let mut count = vec![0u64; nodes.iter().max().unwrap() + 1];
    for k in keys {
        count[s.owner(k, &mut ops)] += 1;
    }
    let max = nodes.iter().map(|&n| count[n]).max().unwrap() as f64;
    let mean = keys.len() as f64 / nodes.len() as f64;
    (max / mean, ops as f64 / keys.len() as f64)
}

/// The keys of the comparison workload: `user:000000` to `user:<n-1>`,
/// zero-padded so key order is numeric order (which range partitioning uses).
pub fn workload_keys(n: usize) -> Vec<String> {
    (0..n).map(|i| format!("user:{i:06}")).collect()
}

/// Build every scheme for 4 nodes, 5 nodes (node 4 added) and 4 nodes
/// (node 2 removed from the 5) and measure them on `keys`.
pub fn compare(keys: &[String]) -> Vec<SchemeRow> {
    let four: Vec<Node> = vec![0, 1, 2, 3];
    let five: Vec<Node> = vec![0, 1, 2, 3, 4];
    let minus2: Vec<Node> = vec![0, 1, 3, 4];
    let mut rows = Vec::new();
    let mut row = |a: &dyn Scheme, b: &dyn Scheme, c: &dyn Scheme| {
        let (skew, ops) = skew_and_cost(keys, b, &five);
        rows.push(SchemeRow {
            scheme: b.name(),
            moved_on_add_pct: moved_pct(keys, a, b),
            moved_on_remove_pct: moved_pct(keys, b, c),
            skew_max_over_mean: skew,
            lookup_ops: ops,
            metadata_entries: b.metadata_entries(),
        });
    };
    row(
        &ModN {
            nodes: four.clone(),
        },
        &ModN {
            nodes: five.clone(),
        },
        &ModN {
            nodes: minus2.clone(),
        },
    );
    for v in [1, 16, 256] {
        row(
            &Ring::new(&four, v),
            &Ring::new(&five, v),
            &Ring::new(&minus2, v),
        );
    }
    row(
        &Rendezvous {
            nodes: four.clone(),
        },
        &Rendezvous {
            nodes: five.clone(),
        },
        &Rendezvous {
            nodes: minus2.clone(),
        },
    );
    row(
        &Jump {
            nodes: four.clone(),
        },
        &Jump {
            nodes: five.clone(),
        },
        &Jump {
            nodes: minus2.clone(),
        },
    );
    let f4 = FixedPartitions::new(256, &four);
    let mut f5 = f4.clone();
    f5.add_node(4);
    let mut f5m = f5.clone();
    f5m.remove_node(2);
    row(&f4, &f5, &f5m);
    // Range partitions: built by inserting the keys in order (splits at
    // 2,500 keys), ranges dealt round-robin over 4 nodes; then whole ranges
    // move onto node 4, then node 2's ranges go to the others.
    let mut r4 = RangeTable::new(0, 2_500, u64::MAX);
    for k in keys {
        r4.insert(k);
    }
    r4.assign_round_robin(&four);
    let mut r5 = r4.clone();
    r5.add_node(4);
    let mut r5m = r5.clone();
    r5m.remove_node(2);
    row(&r4, &r5, &r5m);
    rows
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn jump_hash_matches_the_paper_and_moves_minimally() {
        // Same key, more buckets: the bucket either stays or becomes the new one.
        for k in 0..2_000u64 {
            let h = mix(k);
            for n in 1..20u32 {
                let (a, _) = jump_hash(h, n);
                let (b, _) = jump_hash(h, n + 1);
                assert!(a < n && b < n + 1);
                assert!(b == a || b == n, "key {k}: {a} -> {b} with {n}+1 buckets");
            }
        }
        assert_eq!(jump_hash(0, 1).0, 0);
    }

    #[test]
    fn mod_n_moves_about_80_percent_from_4_to_5_nodes() {
        let keys = workload_keys(20_000);
        let p = moved_pct(
            &keys,
            &ModN {
                nodes: vec![0, 1, 2, 3],
            },
            &ModN {
                nodes: vec![0, 1, 2, 3, 4],
            },
        );
        assert!((78.0..82.0).contains(&p), "{p}");
    }

    #[test]
    fn rendezvous_moves_only_the_removed_nodes_keys() {
        let keys = workload_keys(5_000);
        let five = Rendezvous {
            nodes: vec![0, 1, 2, 3, 4],
        };
        let four = Rendezvous {
            nodes: vec![0, 1, 3, 4],
        };
        let mut ops = 0;
        for k in &keys {
            let (a, b) = (five.owner(k, &mut ops), four.owner(k, &mut ops));
            assert!(a == b || a == 2, "{k} moved from {a} to {b}");
        }
    }

    #[test]
    fn ring_lookup_counts_a_binary_search() {
        let r = Ring::new(&[0, 1, 2, 3, 4], 256);
        let mut ops = 0;
        r.owner("user:000001", &mut ops);
        // 1 hash + ceil(log2(1,280)) = 11 comparisons, give or take one.
        assert!((11..=13).contains(&ops), "{ops}");
        assert_eq!(r.metadata_entries(), 1_280);
    }

    #[test]
    fn fixed_partitions_move_only_onto_the_new_node() {
        let four = FixedPartitions::new(256, &[0, 1, 2, 3]);
        let mut five = four.clone();
        let moved = five.add_node(4);
        assert_eq!(moved.len(), 51); // 256 / 5 rounded down
        for p in 0..256 {
            assert!(four.table[p] == five.table[p] || five.table[p] == 4);
        }
        let c = five.counts();
        assert_eq!(c.iter().sum::<usize>(), 256);
        assert!(c.iter().all(|&n| (51..=52).contains(&n)), "{c:?}");
        let mut minus = five.clone();
        let moved = minus.remove_node(2);
        assert_eq!(moved.len(), c[2]);
        assert_eq!(minus.counts()[2], 0);
    }

    #[test]
    fn the_comparison_has_every_scheme() {
        let rows = compare(&workload_keys(10_000));
        assert_eq!(rows.len(), 8);
        let fixed = rows.iter().find(|r| r.scheme.starts_with("fixed")).unwrap();
        assert!(fixed.moved_on_add_pct < 22.0, "{fixed:?}");
        let modn = &rows[0];
        assert!(modn.moved_on_add_pct > 75.0);
    }
}
