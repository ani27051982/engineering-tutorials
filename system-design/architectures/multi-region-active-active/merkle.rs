//! Merkle trees for anti-entropy between two regions.
//!
//! Keys are hashed into `2^depth` buckets; a leaf is the hash of its
//! bucket's (key, record digest) pairs and an inner node the hash of its two
//! children. Two regions compare roots, then only the children that differ,
//! level by level, so finding `d` differing buckets among `B` costs about
//! `2 d log2(B / d)` node comparisons and `depth` round trips instead of
//! sending every key. Then only the keys in differing buckets are swapped.
//!
//! Anti-entropy is the safety net under replication: it repairs whatever
//! the replication log could not deliver (a log truncated during a long
//! partition, a bug, a restored backup), at the cost of reading every key
//! to build the tree.
//!
//! Author: Animesh Kumar Dubey

use crate::rng::{hash_str, mix};
use crate::store::Store;

/// A Merkle tree over a [`Store`] with `2^depth` leaf buckets.
#[derive(Debug, Clone)]
pub struct MerkleTree {
    depth: u32,
    // Heap layout: node 1 is the root, node i has children 2i and 2i + 1,
    // leaves are 2^depth .. 2^(depth+1).
    nodes: Vec<u64>,
}

/// The bucket of `key` in a tree of `depth` levels.
pub fn bucket(key: &str, depth: u32) -> usize {
    if depth == 0 {
        0
    } else {
        (hash_str(key) >> (64 - depth)) as usize
    }
}

/// The result of comparing two trees.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Diff {
    /// Leaf buckets whose hashes differ.
    pub buckets: Vec<usize>,
    /// Node pairs compared.
    pub comparisons: u64,
    /// Levels walked (one round trip each between two regions).
    pub round_trips: u32,
}

impl MerkleTree {
    /// Build the tree of `store`.
    pub fn build(store: &Store, depth: u32) -> Self {
        assert!(depth <= 20, "depth {depth} too large");
        let leaves = 1usize << depth;
        let mut nodes = vec![0u64; 2 * leaves];
        for (k, r) in store.iter() {
            let i = leaves + bucket(k, depth);
            nodes[i] = mix(nodes[i] ^ mix(hash_str(k) ^ r.digest().rotate_left(29)));
        }
        for i in (1..leaves).rev() {
            nodes[i] = mix(nodes[2 * i] ^ nodes[2 * i + 1].rotate_left(1));
        }
        MerkleTree { depth, nodes }
    }

    /// The root hash.
    pub fn root(&self) -> u64 {
        self.nodes[1]
    }

    /// Depth (levels below the root).
    pub fn depth(&self) -> u32 {
        self.depth
    }

    /// Compare with `o` (same depth), descending only into differing nodes.
    pub fn diff(&self, o: &MerkleTree) -> Diff {
        assert_eq!(self.depth, o.depth, "trees of different depth");
        let leaves = 1usize << self.depth;
        let mut comparisons = 1;
        let mut round_trips = 1;
        let mut frontier = vec![1usize];
        if self.nodes[1] == o.nodes[1] {
            frontier.clear();
        }
        while frontier.first().is_some_and(|&i| i < leaves) {
            round_trips += 1;
            let mut next = Vec::new();
            for i in frontier {
                for c in [2 * i, 2 * i + 1] {
                    comparisons += 1;
                    if self.nodes[c] != o.nodes[c] {
                        next.push(c);
                    }
                }
            }
            frontier = next;
        }
        Diff {
            buckets: frontier.into_iter().map(|i| i - leaves).collect(),
            comparisons,
            round_trips,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::store::{PnCounter, Record};

    fn store(n: usize, skip: &[usize]) -> Store {
        let mut s = Store::new();
        for i in 0..n {
            if skip.contains(&i) {
                continue;
            }
            let mut c = PnCounter::default();
            c.add(0, i as i64 + 1);
            s.merge(&format!("key:{i}"), &Record::Counter(c));
        }
        s
    }

    #[test]
    fn equal_stores_cost_one_comparison() {
        let a = MerkleTree::build(&store(1000, &[]), 8);
        let b = MerkleTree::build(&store(1000, &[]), 8);
        assert_eq!(a.root(), b.root());
        let d = a.diff(&b);
        assert_eq!((d.buckets.len(), d.comparisons, d.round_trips), (0, 1, 1));
    }

    #[test]
    fn diff_finds_exactly_the_buckets_of_missing_keys() {
        let full = store(1000, &[]);
        let part = store(1000, &[7, 300, 301]);
        let (a, b) = (MerkleTree::build(&full, 8), MerkleTree::build(&part, 8));
        let d = a.diff(&b);
        let mut want: Vec<usize> = [7, 300, 301]
            .iter()
            .map(|i| bucket(&format!("key:{i}"), 8))
            .collect();
        want.sort();
        want.dedup();
        assert_eq!(d.buckets, want);
        assert_eq!(d.round_trips, 9);
        assert!(d.comparisons < 60, "{} comparisons", d.comparisons);
        let differing = full.differing_keys(&part);
        assert!(differing.iter().all(|k| d.buckets.contains(&bucket(k, 8))));
    }

    #[test]
    fn depth_zero_is_one_bucket() {
        assert_eq!(bucket("anything", 0), 0);
        let a = MerkleTree::build(&store(5, &[]), 0);
        let b = MerkleTree::build(&store(5, &[2]), 0);
        assert_eq!(a.diff(&b).buckets, vec![0]);
        assert_eq!(a.depth(), 0);
    }
}
