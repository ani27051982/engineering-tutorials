//! Both hash tables vs `std::collections::HashMap`: the same seeded random
//! puts, gets and removes (keys from a small range, negatives included, so
//! updates, collisions, tombstones and resizes all happen) must give the
//! same answers, and the two tables must have the same capacity throughout.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::datastructures::hashtable::chaining::ChainingHashTable;
use dsa::datastructures::hashtable::linearprobing::LinearProbingHashTable;
use std::collections::HashMap;

#[test]
fn hash_tables_agree_with_std_hashmap() {
    let mut rng = SplitMix64::new(501);
    for _ in 0..20 {
        let mut reference: HashMap<i64, i64> = HashMap::new();
        let mut chaining = ChainingHashTable::new();
        let mut probing = LinearProbingHashTable::new();
        let key_range = rng.range(4, 200);
        for _ in 0..1000 {
            let key = rng.range(-key_range, key_range);
            match rng.index(4) {
                0 | 1 => {
                    let value = rng.range(-1000, 1000);
                    let new = reference.insert(key, value).is_none();
                    assert_eq!(chaining.put(key, value), new);
                    assert_eq!(probing.put(key, value), new);
                }
                2 => {
                    let removed = reference.remove(&key).is_some();
                    assert_eq!(chaining.remove(key), removed);
                    assert_eq!(probing.remove(key), removed);
                }
                _ => {
                    assert_eq!(chaining.get(key), reference.get(&key));
                    assert_eq!(probing.get(key), reference.get(&key));
                    assert_eq!(probing.contains(key), reference.contains_key(&key));
                }
            }
            assert_eq!(chaining.len(), reference.len());
            assert_eq!(probing.len(), reference.len());
            assert_eq!(chaining.capacity(), probing.capacity());
        }
        let mut expected: Vec<(i64, i64)> = reference.into_iter().collect();
        expected.sort_unstable();
        assert_eq!(chaining.items(), expected);
        assert_eq!(probing.items(), expected);
    }
}
