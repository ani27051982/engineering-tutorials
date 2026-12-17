//! Named regressions for the two hash tables.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::hashtable::bucket;
use dsa::datastructures::hashtable::chaining::ChainingHashTable;
use dsa::datastructures::hashtable::linearprobing::LinearProbingHashTable;

#[test]
fn probing_remove_leaves_tombstone_not_empty() {
    // Bug: emptying the slot of 9 in the cluster 1, 9, 17 (slots 1, 2, 3)
    // makes a lookup of 17 stop at slot 2 and report it missing.
    let mut table = LinearProbingHashTable::new();
    for key in [1, 9, 17] {
        table.put(key, key);
    }
    assert!(table.remove(9));
    assert_eq!(table.get(17), Some(&17));
    assert!(table.contains(1));
    assert!(!table.contains(9));
}

#[test]
fn probing_tombstones_count_toward_load_factor() {
    // Bug: counting only live keys lets churn fill every slot with
    // tombstones; the next miss then probes forever. This test would hang.
    let mut table = LinearProbingHashTable::new();
    for key in 0..500 {
        assert!(table.put(key, ()));
        assert!(table.remove(key));
        assert!(!table.contains(key + 1_000)); // a miss must terminate
    }
    assert!(table.is_empty());
    assert_eq!(table.capacity(), 8);
}

#[test]
fn hash_negative_keys_use_floored_modulo() {
    // Bug: truncating `%` gives bucket -1 for key -1 (an index error, or a
    // usize underflow in Rust).
    assert_eq!(bucket(-1, 8), 7);
    let mut chaining = ChainingHashTable::new();
    let mut probing = LinearProbingHashTable::new();
    for key in [-1, -9, 7, -17] {
        chaining.put(key, key * 2);
        probing.put(key, key * 2);
    }
    assert_eq!(chaining.items(), probing.items());
    assert_eq!(chaining.get(-17), Some(&-34));
    assert_eq!(probing.get(-9), Some(&-18));
}

#[test]
fn hash_update_does_not_grow_or_double_count() {
    // Bug: treating an update like an insert bumps the size and can
    // trigger a resize although no key was added.
    let mut chaining = ChainingHashTable::new();
    let mut probing = LinearProbingHashTable::new();
    for key in 0..6 {
        chaining.put(key, 0);
        probing.put(key, 0);
    }
    for value in 1..20 {
        assert!(!chaining.put(5, value));
        assert!(!probing.put(5, value));
    }
    assert_eq!((chaining.len(), chaining.capacity()), (6, 8));
    assert_eq!((probing.len(), probing.capacity()), (6, 8));
    assert_eq!(probing.get(5), Some(&19));
}
