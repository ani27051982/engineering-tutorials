//! Merkle trees for anti-entropy: find the keys two replicas disagree on
//! without sending every key.
//!
//! Each replica hashes its keys into `2^depth` leaves by key hash (so both
//! sides put a key in the same leaf); a leaf's hash covers every
//! `(key, digest of its versions)` in it, and each inner node hashes its two
//! children. Two replicas compare roots; where hashes differ they descend,
//! and only the keys under differing leaves are exchanged. With `d` differing
//! keys out of `n`, that is about `2 * d * depth` hashes plus the keys of
//! `d` leaves instead of all `n` keys (Cassandra builds such trees per token
//! range during `nodetool repair`; Dynamo and Riak keep them up to date).
//!
//! Author: Animesh Kumar Dubey

use crate::rng::{hash_str, mix};

/// A Merkle tree over `(key, digest)` pairs.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MerkleTree {
    depth: u32,
    /// `levels[0]` is the root; `levels[depth]` the `2^depth` leaves.
    levels: Vec<Vec<u64>>,
}

/// The leaf a key falls in for a tree of `depth` levels.
pub fn leaf_of(key: &str, depth: u32) -> usize {
    if depth == 0 {
        0
    } else {
        (hash_str(key) >> (64 - depth)) as usize
    }
}

impl MerkleTree {
    /// Build a tree from every `(key, digest)` a replica holds for the range.
    pub fn build<'a>(entries: impl IntoIterator<Item = (&'a str, u64)>, depth: u32) -> Self {
        assert!(depth <= 20, "depth");
        let mut leaves = vec![0u64; 1 << depth];
        for (k, d) in entries {
            // Order-independent within a leaf (wrapping sum of mixed entries).
            let l = leaf_of(k, depth);
            leaves[l] = leaves[l].wrapping_add(mix(hash_str(k) ^ d.rotate_left(29)));
        }
        let mut levels = vec![leaves];
        while levels[0].len() > 1 {
            let below = &levels[0];
            let up: Vec<u64> = below
                .chunks(2)
                .map(|p| mix(p[0] ^ p[1].rotate_left(17) ^ 0xA5A5))
                .collect();
            levels.insert(0, up);
        }
        MerkleTree { depth, levels }
    }

    /// The root hash.
    pub fn root(&self) -> u64 {
        self.levels[0][0]
    }

    /// The depth.
    pub fn depth(&self) -> u32 {
        self.depth
    }

    /// Compare two trees top-down. Returns the differing leaves and the
    /// number of hashes compared (what the replicas would exchange).
    pub fn diff(&self, other: &MerkleTree) -> (Vec<usize>, u64) {
        assert_eq!(self.depth, other.depth, "same depth");
        let mut compared = 1;
        if self.root() == other.root() {
            return (Vec::new(), compared);
        }
        let mut frontier = vec![0usize];
        for level in 1..=self.depth as usize {
            let mut next = Vec::new();
            for i in frontier {
                for c in [2 * i, 2 * i + 1] {
                    compared += 1;
                    if self.levels[level][c] != other.levels[level][c] {
                        next.push(c);
                    }
                }
            }
            frontier = next;
        }
        (frontier, compared)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn equal_sets_have_equal_roots_in_any_order() {
        let a = MerkleTree::build([("x", 1), ("y", 2), ("z", 3)], 4);
        let b = MerkleTree::build([("z", 3), ("x", 1), ("y", 2)], 4);
        assert_eq!(a, b);
        assert_eq!(a.diff(&b), (vec![], 1));
    }

    #[test]
    fn diff_finds_exactly_the_leaves_that_differ() {
        let keys: Vec<String> = (0..10_000).map(|i| format!("k{i}")).collect();
        let a = MerkleTree::build(keys.iter().map(|k| (k.as_str(), 7)), 10);
        let changed = ["k5", "k777", "k9999"];
        let b = MerkleTree::build(
            keys.iter().map(|k| {
                (
                    k.as_str(),
                    if changed.contains(&k.as_str()) { 8 } else { 7 },
                )
            }),
            10,
        );
        let (leaves, compared) = a.diff(&b);
        let mut want: Vec<usize> = changed.iter().map(|k| leaf_of(k, 10)).collect();
        want.sort();
        want.dedup();
        assert_eq!(leaves, want);
        // About 2 * depth hashes per differing key, far fewer than 10,000 keys.
        assert!(compared <= 1 + 2 * 10 * 3, "{compared}");
        // A key missing on one side is a difference too.
        let c = MerkleTree::build(keys.iter().skip(1).map(|k| (k.as_str(), 7)), 10);
        assert_eq!(a.diff(&c).0, vec![leaf_of("k0", 10)]);
    }
}
