//! Merkle trees: finding the few keys two replicas disagree on without
//! sending every key.
//!
//! The key space (the 64-bit ring) is split into `2^depth` equal ranges,
//! one per leaf. A leaf's hash covers every `(key, digest)` in its range;
//! each inner node hashes its two children, up to one root hash.
//!
//! Two replicas compare roots first. Equal roots mean equal data: one hash
//! exchanged and done. Otherwise they compare the two children of each
//! differing node, level by level, and only descend where hashes differ.
//! With `d` differing keys among `k`, that costs roughly `2 x d x depth`
//! hash comparisons instead of sending all `k` keys, which is why Dynamo,
//! Cassandra and Riak use Merkle trees for anti-entropy (Dynamo paper,
//! section 4.7).
//!
//! The trade-off is the leaf size. Few leaves: cheap trees, but one stale
//! key makes a whole large range be compared key by key. Many leaves: more
//! hashes to keep and exchange, less data per mismatch.
//!
//! Author: Animesh Kumar Dubey

use crate::hash::hash64;
use crate::ring::Ring;

/// The hash of an empty leaf.
fn empty_leaf() -> u64 {
    hash64(b"")
}

fn combine(left: u64, right: u64) -> u64 {
    let mut b = [0u8; 16];
    b[..8].copy_from_slice(&left.to_be_bytes());
    b[8..].copy_from_slice(&right.to_be_bytes());
    hash64(&b)
}

/// A complete binary hash tree over `2^depth` key ranges.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MerkleTree {
    depth: u32,
    /// `levels[0]` is the root (one hash), `levels[depth]` the leaves.
    levels: Vec<Vec<u64>>,
}

/// The outcome of comparing two trees.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TreeDiff {
    /// Leaves (key ranges) whose hashes differ, in order.
    pub leaves: Vec<usize>,
    /// Hash comparisons made (the root counts as one).
    pub hashes_compared: usize,
}

impl MerkleTree {
    /// Most supported depth (2^16 leaves).
    pub const MAX_DEPTH: u32 = 16;

    /// The leaf holding `key` at this depth: the top `depth` bits of the
    /// key's ring position, so each leaf is one contiguous arc of the ring.
    pub fn leaf_of(key: &str, depth: u32) -> usize {
        if depth == 0 {
            0
        } else {
            (Ring::key_point(key) >> (64 - depth)) as usize
        }
    }

    /// Build a tree from `(key, digest)` pairs (any order; depth is capped
    /// at [`Self::MAX_DEPTH`]).
    pub fn build(depth: u32, entries: &[(String, u64)]) -> Self {
        let depth = depth.min(Self::MAX_DEPTH);
        let mut buckets: Vec<Vec<(&str, u64)>> = vec![Vec::new(); 1 << depth];
        for (k, d) in entries {
            buckets[Self::leaf_of(k, depth)].push((k.as_str(), *d));
        }
        let leaves: Vec<u64> = buckets
            .into_iter()
            .map(|mut b| {
                if b.is_empty() {
                    return empty_leaf();
                }
                // Sort so the hash does not depend on the order keys were
                // written in on each replica.
                b.sort();
                let mut bytes = Vec::new();
                for (k, d) in b {
                    bytes.extend_from_slice(k.as_bytes());
                    bytes.push(0);
                    bytes.extend_from_slice(&d.to_be_bytes());
                }
                hash64(&bytes)
            })
            .collect();
        let mut levels = vec![leaves];
        while levels[0].len() > 1 {
            let up: Vec<u64> = levels[0].chunks(2).map(|p| combine(p[0], p[1])).collect();
            levels.insert(0, up);
        }
        MerkleTree { depth, levels }
    }

    /// The tree's depth (leaves = 2^depth).
    pub fn depth(&self) -> u32 {
        self.depth
    }

    /// The root hash.
    pub fn root(&self) -> u64 {
        self.levels[0][0]
    }

    /// The hashes of one level (0 = root).
    pub fn level(&self, i: usize) -> &[u64] {
        &self.levels[i]
    }

    /// Compare with a tree of the same depth, descending only into
    /// subtrees whose hashes differ.
    ///
    /// # Panics
    /// If the depths differ (the trees would cover different ranges).
    pub fn diff(&self, other: &MerkleTree) -> TreeDiff {
        assert_eq!(
            self.depth, other.depth,
            "trees of different depths cannot be compared"
        );
        let mut compared = 1;
        if self.root() == other.root() {
            return TreeDiff {
                leaves: Vec::new(),
                hashes_compared: compared,
            };
        }
        let mut differing = vec![0usize]; // indexes at the current level
        for level in 1..=self.depth as usize {
            let mut next = Vec::new();
            for &i in &differing {
                for child in [2 * i, 2 * i + 1] {
                    compared += 1;
                    if self.levels[level][child] != other.levels[level][child] {
                        next.push(child);
                    }
                }
            }
            differing = next;
        }
        TreeDiff {
            leaves: differing,
            hashes_compared: compared,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entries(n: usize) -> Vec<(String, u64)> {
        (0..n)
            .map(|i| (format!("key-{i}"), i as u64 * 7 + 1))
            .collect()
    }

    #[test]
    fn equal_data_equal_roots_one_comparison() {
        let a = MerkleTree::build(6, &entries(500));
        let mut shuffled = entries(500);
        shuffled.reverse();
        let b = MerkleTree::build(6, &shuffled);
        assert_eq!(a.root(), b.root(), "order of insertion does not matter");
        assert_eq!(
            a.diff(&b),
            TreeDiff {
                leaves: vec![],
                hashes_compared: 1
            }
        );
        assert_eq!(a.level(6).len(), 64);
        assert_eq!(a.depth(), 6);
    }

    #[test]
    fn one_changed_key_is_found_in_its_leaf() {
        let base = entries(500);
        let mut changed = base.clone();
        changed[123].1 ^= 1;
        let (a, b) = (MerkleTree::build(6, &base), MerkleTree::build(6, &changed));
        let d = a.diff(&b);
        assert_eq!(d.leaves, vec![MerkleTree::leaf_of("key-123", 6)]);
        assert_eq!(
            d.hashes_compared,
            1 + 2 * 6,
            "root, then both children at each of 6 levels"
        );
    }

    #[test]
    fn missing_key_on_one_side_is_a_difference() {
        let base = entries(50);
        let fewer: Vec<_> = base.iter().filter(|(k, _)| k != "key-7").cloned().collect();
        let d = MerkleTree::build(4, &base).diff(&MerkleTree::build(4, &fewer));
        assert_eq!(d.leaves, vec![MerkleTree::leaf_of("key-7", 4)]);
    }

    #[test]
    fn every_leaf_differing_compares_every_node() {
        let a = MerkleTree::build(3, &entries(400));
        let other: Vec<_> = entries(400).into_iter().map(|(k, d)| (k, d + 1)).collect();
        let d = a.diff(&MerkleTree::build(3, &other));
        assert_eq!(d.leaves, (0..8).collect::<Vec<_>>());
        assert_eq!(d.hashes_compared, 1 + 2 + 4 + 8);
    }

    #[test]
    fn depth_zero_and_cap() {
        let t = MerkleTree::build(0, &entries(3));
        assert_eq!(t.level(0).len(), 1);
        assert_eq!(MerkleTree::leaf_of("x", 0), 0);
        assert_eq!(MerkleTree::build(40, &[]).depth(), MerkleTree::MAX_DEPTH);
        assert_eq!(
            MerkleTree::build(2, &[]).root(),
            MerkleTree::build(2, &[]).root()
        );
    }

    #[test]
    #[should_panic(expected = "different depths")]
    fn comparing_different_depths_panics() {
        MerkleTree::build(2, &[]).diff(&MerkleTree::build(3, &[]));
    }
}
