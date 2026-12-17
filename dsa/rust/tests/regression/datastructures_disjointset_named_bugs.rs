//! Named regressions for union-find.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::disjointset::DisjointSet;

#[test]
fn union_by_rank_tie_makes_first_root_parent() {
    // Bug: on equal ranks attaching the first root under the second gives
    // a different representative than every other language.
    let mut sets = DisjointSet::new(4);
    sets.union(1, 0).unwrap();
    assert_eq!(sets.find(0), Ok(1));
    sets.union(3, 2).unwrap();
    sets.union(2, 0).unwrap(); // roots 3 and 1, both rank 1: 3 wins
    assert_eq!(sets.find(1), Ok(3));
}

#[test]
fn union_by_rank_increments_rank_only_on_tie() {
    // Bug: bumping the rank on every union makes a small tree "outrank" a
    // bigger one later, flipping which root survives.
    let mut sets = DisjointSet::new(6);
    sets.union(0, 1).unwrap(); // rank(0) = 1
    sets.union(0, 2).unwrap(); // 2 joins under 0, rank(0) stays 1
    sets.union(3, 4).unwrap(); // rank(3) = 1
    sets.union(5, 3).unwrap(); // rank 0 < 1: 5 goes under 3, rank(3) stays 1
    sets.union(0, 3).unwrap(); // tie at rank 1: 0 wins
    assert_eq!(sets.find(5), Ok(0));
}

#[test]
fn union_same_set_returns_false_and_keeps_count() {
    // Bug: decrementing the set count on every union call.
    let mut sets = DisjointSet::new(3);
    assert_eq!(sets.union(0, 1), Ok(true));
    assert_eq!(sets.union(1, 0), Ok(false));
    assert_eq!(sets.union(0, 0), Ok(false));
    assert_eq!(sets.count(), 2);
    assert_eq!(sets.size_of(1), Ok(2));
}
