//! # Hash table with separate chaining
//!
//! Each bucket is a `Vec` of `(key, value)` entries. A key's bucket is
//! [`bucket(key, capacity)`](super::bucket); every operation scans only that
//! bucket's chain. With the load factor capped at 3/4 the average chain has
//! fewer than one entry, so the scan is O(1) expected. The worst case (all
//! keys in one bucket) is O(n).
//!
//! | Operation | Expected | Worst |
//! |---|---|---|
//! | `put`, `get`, `contains`, `remove` | O(1) | O(n) |
//! | `put` that resizes | O(n), amortised O(1) | O(n) |
//! | `keys`, `items` | O(n log n) (sorted output) | |
//!
//! `put` on an existing key updates the value **in place** and never
//! resizes: the number of entries did not change, so neither did the load.
//!
//! Author: Animesh Kumar Dubey

use super::{bucket, exceeds_load_factor, INITIAL_CAPACITY};

/// A hash table from `i64` keys to `V`, resolving collisions by chaining.
///
/// Invariants (true after every public method returns):
/// * `buckets.len()` is the capacity (8, 16, 32, ...) and
///   `4 * len <= 3 * capacity`.
/// * Every entry `(k, _)` sits in `buckets[bucket(k, capacity)]` and no key
///   appears twice. `len` is the total number of entries.
///
/// ```
/// use dsa::datastructures::hashtable::chaining::ChainingHashTable;
///
/// let mut table = ChainingHashTable::new();
/// assert!(table.put(1, "one"));
/// assert!(table.put(9, "nine")); // same bucket as 1 at capacity 8
/// assert!(!table.put(1, "uno")); // update, not a new key
/// assert_eq!(table.get(1), Some(&"uno"));
/// assert!(table.remove(9));
/// assert_eq!(table.keys(), vec![1]);
/// ```
#[derive(Debug, Clone)]
pub struct ChainingHashTable<V> {
    buckets: Vec<Vec<(i64, V)>>,
    len: usize,
}

impl<V> Default for ChainingHashTable<V> {
    fn default() -> Self {
        Self::new()
    }
}

impl<V> ChainingHashTable<V> {
    /// Creates an empty table with [`INITIAL_CAPACITY`] buckets. O(1).
    pub fn new() -> Self {
        Self {
            buckets: Self::empty_buckets(INITIAL_CAPACITY),
            len: 0,
        }
    }

    /// Number of entries. O(1). (Called `size` in the fixtures.)
    pub fn len(&self) -> usize {
        self.len
    }

    /// `true` when the table has no entries. O(1).
    pub fn is_empty(&self) -> bool {
        self.len == 0
    }

    /// Number of buckets. O(1).
    pub fn capacity(&self) -> usize {
        self.buckets.len()
    }

    /// Stores `value` under `key`. Returns `true` if the key was new and
    /// `false` if an existing value was replaced. O(1) expected.
    ///
    /// A new key first checks the load factor and, if needed, doubles the
    /// table; then the entry goes at the end of its chain.
    pub fn put(&mut self, key: i64, value: V) -> bool {
        let index = bucket(key, self.capacity());
        if let Some(entry) = self.buckets[index].iter_mut().find(|(k, _)| *k == key) {
            entry.1 = value;
            return false;
        }
        if exceeds_load_factor(self.len, self.capacity()) {
            self.grow();
        }
        let index = bucket(key, self.capacity()); // the capacity may have changed
        self.buckets[index].push((key, value));
        self.len += 1;
        true
    }

    /// The value stored under `key`, or `None`. O(1) expected.
    /// (The fixtures expect `get` of a missing key to be an error.)
    pub fn get(&self, key: i64) -> Option<&V> {
        self.chain(key)
            .iter()
            .find(|(k, _)| *k == key)
            .map(|(_, v)| v)
    }

    /// `true` if `key` is stored. O(1) expected.
    pub fn contains(&self, key: i64) -> bool {
        self.get(key).is_some()
    }

    /// Removes `key`; returns whether it was present. O(1) expected.
    pub fn remove(&mut self, key: i64) -> bool {
        let index = bucket(key, self.capacity());
        let chain = &mut self.buckets[index];
        match chain.iter().position(|(k, _)| *k == key) {
            Some(position) => {
                // Order inside a chain does not matter, but `remove` keeps it
                // anyway so the chains stay easy to reason about.
                chain.remove(position);
                self.len -= 1;
                true
            }
            None => false,
        }
    }

    /// All keys, ascending. O(n log n).
    pub fn keys(&self) -> Vec<i64> {
        let mut keys: Vec<i64> = self.buckets.iter().flatten().map(|(k, _)| *k).collect();
        keys.sort_unstable();
        keys
    }

    fn chain(&self, key: i64) -> &[(i64, V)] {
        &self.buckets[bucket(key, self.capacity())]
    }

    /// Doubles the bucket count and re-buckets every entry: buckets in
    /// order, each chain front to back, appending to the new chains. O(n).
    fn grow(&mut self) {
        let new_capacity = self.capacity() * 2;
        let old = std::mem::replace(&mut self.buckets, Self::empty_buckets(new_capacity));
        for (key, value) in old.into_iter().flatten() {
            self.buckets[bucket(key, new_capacity)].push((key, value));
        }
    }

    fn empty_buckets(capacity: usize) -> Vec<Vec<(i64, V)>> {
        (0..capacity).map(|_| Vec::new()).collect()
    }
}

impl<V: Clone> ChainingHashTable<V> {
    /// All `(key, value)` pairs sorted by key. O(n log n).
    pub fn items(&self) -> Vec<(i64, V)> {
        let mut items: Vec<(i64, V)> = self.buckets.iter().flatten().cloned().collect();
        items.sort_unstable_by_key(|(k, _)| *k);
        items
    }
}

impl<V> FromIterator<(i64, V)> for ChainingHashTable<V> {
    /// Builds a table with `put` for every pair; later pairs win.
    fn from_iter<I: IntoIterator<Item = (i64, V)>>(iter: I) -> Self {
        let mut table = Self::new();
        for (key, value) in iter {
            table.put(key, value);
        }
        table
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_table() {
        let mut table: ChainingHashTable<i32> = ChainingHashTable::new();
        assert!(table.is_empty());
        assert_eq!(table.capacity(), 8);
        assert_eq!(table.get(1), None);
        assert!(!table.contains(1));
        assert!(!table.remove(1));
        assert!(table.keys().is_empty());
        assert!(table.items().is_empty());
    }

    #[test]
    fn colliding_keys_share_a_chain() {
        let mut table = ChainingHashTable::new();
        for key in [1, 9, 17, -7] {
            assert!(table.put(key, key * 10));
        }
        assert_eq!(table.buckets[1].len(), 4);
        assert!(table.remove(9));
        assert_eq!(table.get(17), Some(&170));
        assert_eq!(table.get(-7), Some(&-70));
        assert_eq!(table.items(), vec![(-7, -70), (1, 10), (17, 170)]);
    }

    #[test]
    fn negative_keys_use_floored_modulo() {
        let mut table = ChainingHashTable::new();
        table.put(-1, 'a');
        assert_eq!(table.buckets[7], vec![(-1, 'a')]);
        assert_eq!(table.get(-1), Some(&'a'));
    }

    #[test]
    fn grows_at_load_factor_three_quarters() {
        let mut table = ChainingHashTable::new();
        for key in 0..6 {
            table.put(key, ());
        }
        assert_eq!(table.capacity(), 8);
        table.put(6, ());
        assert_eq!(table.capacity(), 16);
        for key in 7..13 {
            table.put(key, ());
        }
        assert_eq!(table.capacity(), 32);
        assert_eq!(table.keys(), (0..13).collect::<Vec<_>>());
    }

    #[test]
    fn update_does_not_grow_or_double_count() {
        let mut table: ChainingHashTable<i32> = (0..6).map(|k| (k, 0)).collect();
        for round in 1..10 {
            assert!(!table.put(3, round));
        }
        assert_eq!(table.len(), 6);
        assert_eq!(table.capacity(), 8);
        assert_eq!(table.get(3), Some(&9));
    }

    #[test]
    fn never_shrinks() {
        let mut table: ChainingHashTable<()> = (0..20).map(|k| (k, ())).collect();
        for key in 0..20 {
            assert!(table.remove(key));
        }
        assert!(table.is_empty());
        assert_eq!(table.capacity(), 32);
    }
}
