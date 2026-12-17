//! # Disjoint set (union-find)
//!
//! Keeps the elements `0..n` partitioned into groups and answers two
//! questions fast: "are `a` and `b` in the same group?" and "merge the
//! groups of `a` and `b`". Each group is a tree of `parent` links whose
//! root is the group's **representative**: `find(x)` follows parents up to
//! the root, and `union(a, b)` hangs one root under the other.
//!
//! Two tricks make the trees almost flat:
//!
//! * **Union by rank**: `rank` is an upper bound on a root's tree height.
//!   The root with the smaller rank goes under the other, so heights grow
//!   only when two equal-rank trees merge (then the winner's rank goes up
//!   by one). The exact rule, shared by every language here because the
//!   fixtures compare roots: on a tie the **first** argument's root wins.
//! * **Path compression**: after `find(x)` locates the root, every node on
//!   the path is pointed straight at it, so the next `find` is one step.
//!   Compression never changes *which* node is the root.
//!
//! Together they give O(α(n)) amortised per operation, where α is the
//! inverse Ackermann function: at most 4 for any n that fits in memory.
//!
//! | Operation | Time |
//! |---|---|
//! | `find`, `union`, `connected`, `size_of` | O(α(n)) amortised |
//! | `count` | O(1) |
//! | `groups` | O(n α(n)), already in sorted order |
//!
//! Uses: Kruskal's minimum spanning tree, connected components while edges
//! arrive, cycle detection in undirected graphs, percolation, image
//! segmentation.
//!
//! Author: Animesh Kumar Dubey

use crate::DsaError;

/// Union-find over `0..n` with union by rank and path compression.
///
/// Invariants (true after every public method returns):
/// * Following `parent` from any element reaches a root (`parent[r] == r`)
///   without cycles.
/// * `size[r]` is the number of elements whose root is `r` (only roots'
///   entries are meaningful), and `sets` is the number of roots.
///
/// `find` takes `&mut self` because path compression rewrites links even
/// though the partition does not change.
///
/// ```
/// use dsa::datastructures::disjointset::DisjointSet;
///
/// let mut sets = DisjointSet::new(5);
/// assert_eq!(sets.union(0, 1), Ok(true));
/// assert_eq!(sets.union(3, 4), Ok(true));
/// assert_eq!(sets.union(1, 0), Ok(false)); // already together
/// assert_eq!(sets.connected(0, 4), Ok(false));
/// assert_eq!(sets.count(), 3);
/// assert_eq!(sets.groups(), vec![vec![0, 1], vec![2], vec![3, 4]]);
/// ```
#[derive(Debug, Clone)]
pub struct DisjointSet {
    parent: Vec<usize>,
    rank: Vec<u32>,
    size: Vec<usize>,
    sets: usize,
}

impl DisjointSet {
    /// `n` singleton sets `{0}, {1}, ..., {n − 1}`. O(n).
    pub fn new(n: usize) -> Self {
        Self {
            parent: (0..n).collect(),
            rank: vec![0; n],
            size: vec![1; n],
            sets: n,
        }
    }

    /// Number of elements `n`. O(1).
    pub fn len(&self) -> usize {
        self.parent.len()
    }

    /// `true` when there are no elements at all. O(1).
    pub fn is_empty(&self) -> bool {
        self.parent.is_empty()
    }

    /// The representative (root) of `x`'s set. O(α(n)) amortised.
    ///
    /// Two passes: walk up to the root, then walk the same path again
    /// pointing every node directly at the root (full path compression).
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `x < n`.
    pub fn find(&mut self, x: usize) -> Result<usize, DsaError> {
        self.check(x)?;
        let mut root = x;
        while self.parent[root] != root {
            root = self.parent[root];
        }
        let mut node = x;
        while self.parent[node] != root {
            let next = self.parent[node];
            self.parent[node] = root;
            node = next;
        }
        Ok(root)
    }

    /// Merges the sets of `a` and `b`. Returns `true` if two sets became
    /// one, `false` if they were already the same set (nothing changes,
    /// `count` included). O(α(n)) amortised.
    ///
    /// The lower-rank root goes under the higher-rank one; on equal ranks
    /// `b`'s root goes under `a`'s root and only then does a rank grow.
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless both are `< n`.
    pub fn union(&mut self, a: usize, b: usize) -> Result<bool, DsaError> {
        let (ra, rb) = (self.find(a)?, self.find(b)?);
        if ra == rb {
            return Ok(false);
        }
        let (winner, loser) = match self.rank[ra].cmp(&self.rank[rb]) {
            std::cmp::Ordering::Less => (rb, ra),
            std::cmp::Ordering::Greater => (ra, rb),
            std::cmp::Ordering::Equal => {
                self.rank[ra] += 1;
                (ra, rb)
            }
        };
        self.parent[loser] = winner;
        self.size[winner] += self.size[loser];
        self.sets -= 1;
        Ok(true)
    }

    /// `true` if `a` and `b` are in the same set. O(α(n)) amortised.
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless both are `< n`.
    pub fn connected(&mut self, a: usize, b: usize) -> Result<bool, DsaError> {
        Ok(self.find(a)? == self.find(b)?)
    }

    /// Number of disjoint sets. O(1).
    pub fn count(&self) -> usize {
        self.sets
    }

    /// Size of the set containing `x`. O(α(n)) amortised.
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `x < n`.
    pub fn size_of(&mut self, x: usize) -> Result<usize, DsaError> {
        let root = self.find(x)?;
        Ok(self.size[root])
    }

    /// Every set as an ascending list, the sets ordered by their smallest
    /// element. Scanning `x` upwards visits each set's smallest element
    /// first, so the groups are created in the right order with no sort.
    /// O(n α(n)).
    pub fn groups(&mut self) -> Vec<Vec<usize>> {
        let n = self.len();
        let mut group_of_root: Vec<Option<usize>> = vec![None; n];
        let mut groups: Vec<Vec<usize>> = Vec::new();
        for x in 0..n {
            let root = self.root_of(x);
            let index = *group_of_root[root].get_or_insert_with(|| {
                groups.push(Vec::new());
                groups.len() - 1
            });
            groups[index].push(x);
        }
        groups
    }

    /// `find` for an index known to be valid.
    fn root_of(&mut self, x: usize) -> usize {
        self.find(x).unwrap_or(x)
    }

    fn check(&self, x: usize) -> Result<(), DsaError> {
        if x < self.len() {
            Ok(())
        } else {
            Err(DsaError::IndexOutOfBounds {
                index: x,
                len: self.len(),
            })
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_and_singletons() {
        let mut empty = DisjointSet::new(0);
        assert!(empty.is_empty());
        assert_eq!(empty.count(), 0);
        assert!(empty.groups().is_empty());
        assert_eq!(
            empty.find(0),
            Err(DsaError::IndexOutOfBounds { index: 0, len: 0 })
        );
        let mut sets = DisjointSet::new(3);
        assert_eq!(sets.find(2), Ok(2));
        assert_eq!(sets.size_of(1), Ok(1));
        assert_eq!(sets.groups(), vec![vec![0], vec![1], vec![2]]);
    }

    #[test]
    fn tie_makes_first_root_the_parent() {
        let mut sets = DisjointSet::new(4);
        sets.union(2, 1).unwrap();
        assert_eq!(sets.find(1), Ok(2));
        sets.union(3, 0).unwrap();
        // Two rank-1 trees: the first argument's root (2) wins.
        sets.union(1, 0).unwrap();
        assert_eq!(sets.find(3), Ok(2));
    }

    #[test]
    fn rank_increments_only_on_tie() {
        let mut sets = DisjointSet::new(5);
        sets.union(0, 1).unwrap(); // rank[0] = 1
        sets.union(2, 0).unwrap(); // rank 0 < 1: 2 goes under 0, rank stays 1
        assert_eq!(sets.rank[0], 1);
        assert_eq!(sets.find(2), Ok(0));
        sets.union(3, 4).unwrap(); // rank[3] = 1
        sets.union(3, 0).unwrap(); // tie again: 0 under 3, rank[3] = 2
        assert_eq!(sets.rank[3], 2);
        assert_eq!(sets.find(1), Ok(3));
    }

    #[test]
    fn union_same_set_keeps_count() {
        let mut sets = DisjointSet::new(3);
        assert_eq!(sets.union(0, 1), Ok(true));
        assert_eq!(sets.union(1, 0), Ok(false));
        assert_eq!(sets.union(2, 2), Ok(false));
        assert_eq!(sets.count(), 2);
        assert_eq!(sets.size_of(0), Ok(2));
        assert!(sets.union(0, 3).is_err());
        assert_eq!(sets.count(), 2);
    }

    #[test]
    fn path_compression_flattens_without_changing_roots() {
        let mut sets = DisjointSet::new(8);
        for (a, b) in [(0, 1), (2, 3), (0, 2), (4, 5), (6, 7), (4, 6), (0, 4)] {
            sets.union(a, b).unwrap();
        }
        let root = sets.find(7).unwrap();
        assert_eq!(sets.parent[7], root, "7 now points at the root");
        assert!((0..8).all(|x| sets.find(x) == Ok(root)));
        assert_eq!(sets.size_of(5), Ok(8));
        assert_eq!(sets.groups(), vec![(0..8).collect::<Vec<_>>()]);
    }
}
