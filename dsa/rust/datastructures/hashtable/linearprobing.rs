//! # Hash table with open addressing and linear probing
//!
//! Every slot holds at most one entry. A key starts at its home slot
//! [`bucket(key, capacity)`](super::bucket) and, if that is taken by another
//! key, tries the next slot, then the next (wrapping at the end): the
//! **probe sequence** `home, home + 1, home + 2, ... (mod capacity)`. A
//! lookup follows the same sequence and stops at the first **empty** slot,
//! because an insert would have stopped there too.
//!
//! ## Why deletion leaves a tombstone
//!
//! Suppose 1, 9 and 17 all hash to slot 1, so they sit in slots 1, 2, 3.
//! If `remove(9)` emptied slot 2, a later `get(17)` would start at slot 1,
//! see 1, step to slot 2, find it empty and wrongly stop. So `remove` puts a
//! **tombstone** there instead: lookups walk past it, and `put` may reuse it.
//!
//! Tombstones occupy slots without holding data, so they count toward the
//! load factor. When `live + tombstones + 1` would exceed 3/4 of the slots,
//! the table is rebuilt: at **double** the capacity if the live entries
//! alone need it, otherwise at the **same** capacity, which just clears the
//! tombstones. Either way at least a quarter of the slots stay empty, so
//! every probe ends.
//!
//! | Operation | Expected | Worst |
//! |---|---|---|
//! | `put`, `get`, `contains`, `remove` | O(1) | O(n) |
//! | `put` that rebuilds | O(n), amortised O(1) | O(n) |
//! | `keys`, `items` | O(n log n) (sorted output) | |
//!
//! Open addressing keeps everything in one flat array, which is friendlier
//! to the CPU cache than chains; Rust's own `HashMap` (hashbrown) is an
//! open-addressing table, with smarter probing.
//!
//! Author: Animesh Kumar Dubey

use super::{bucket, exceeds_load_factor, INITIAL_CAPACITY};

/// One slot of the table.
#[derive(Debug, Clone)]
enum Slot<V> {
    /// Never used since the last rebuild: a probe stops here.
    Empty,
    /// Held an entry that was removed: a probe walks past it.
    Tombstone,
    /// A live entry.
    Occupied(i64, V),
}

/// What a probe for a key found.
enum Probe {
    /// The key is in this slot.
    Found(usize),
    /// The key is absent; `empty` ended the probe and `tombstone` is the
    /// first tombstone passed on the way, if any.
    Absent {
        empty: usize,
        tombstone: Option<usize>,
    },
}

/// A hash table from `i64` keys to `V` using linear probing.
///
/// Invariants (true after every public method returns):
/// * `slots.len()` is the capacity and
///   `4 * (len + tombstones) <= 3 * capacity`, so at least one slot is
///   `Empty` and every probe terminates.
/// * Every live key `k` is reachable from `bucket(k, capacity)` by walking
///   forward over non-`Empty` slots, and appears once.
///
/// ```
/// use dsa::datastructures::hashtable::linearprobing::LinearProbingHashTable;
///
/// let mut table = LinearProbingHashTable::new();
/// for key in [1, 9, 17] {
///     table.put(key, key * 10); // slots 1, 2, 3
/// }
/// assert!(table.remove(9)); // slot 2 becomes a tombstone...
/// assert_eq!(table.get(17), Some(&170)); // ...so 17 is still found
/// ```
#[derive(Debug, Clone)]
pub struct LinearProbingHashTable<V> {
    slots: Vec<Slot<V>>,
    len: usize,
    tombstones: usize,
}

impl<V> Default for LinearProbingHashTable<V> {
    fn default() -> Self {
        Self::new()
    }
}

impl<V> LinearProbingHashTable<V> {
    /// Creates an empty table with [`INITIAL_CAPACITY`] slots. O(1).
    pub fn new() -> Self {
        Self {
            slots: Self::empty_slots(INITIAL_CAPACITY),
            len: 0,
            tombstones: 0,
        }
    }

    /// Number of live entries. O(1). (Called `size` in the fixtures.)
    pub fn len(&self) -> usize {
        self.len
    }

    /// `true` when the table has no live entries. O(1).
    pub fn is_empty(&self) -> bool {
        self.len == 0
    }

    /// Number of slots. O(1).
    pub fn capacity(&self) -> usize {
        self.slots.len()
    }

    /// Stores `value` under `key`. Returns `true` if the key was new and
    /// `false` if an existing value was replaced. O(1) expected.
    ///
    /// 1. Probe for the key, remembering the first tombstone passed.
    ///    Found: replace the value.
    /// 2. New key and the table is too full counting tombstones: rebuild
    ///    (double, or same size to clear tombstones), then store the key in
    ///    the first empty slot of its probe sequence.
    /// 3. Otherwise reuse the first tombstone passed, or else the empty slot
    ///    that ended the probe.
    pub fn put(&mut self, key: i64, value: V) -> bool {
        let (empty, tombstone) = match self.probe(key) {
            Probe::Found(index) => {
                self.slots[index] = Slot::Occupied(key, value);
                return false;
            }
            Probe::Absent { empty, tombstone } => (empty, tombstone),
        };
        if exceeds_load_factor(self.len + self.tombstones, self.capacity()) {
            let capacity = if exceeds_load_factor(self.len, self.capacity()) {
                self.capacity() * 2
            } else {
                self.capacity()
            };
            self.rebuild(capacity);
            self.store_in_first_empty(key, value);
        } else if let Some(index) = tombstone {
            self.slots[index] = Slot::Occupied(key, value);
            self.tombstones -= 1;
        } else {
            self.slots[empty] = Slot::Occupied(key, value);
        }
        self.len += 1;
        true
    }

    /// The value stored under `key`, or `None`. O(1) expected.
    /// (The fixtures expect `get` of a missing key to be an error.)
    pub fn get(&self, key: i64) -> Option<&V> {
        match self.probe(key) {
            Probe::Found(index) => match &self.slots[index] {
                Slot::Occupied(_, value) => Some(value),
                _ => None,
            },
            Probe::Absent { .. } => None,
        }
    }

    /// `true` if `key` is stored. O(1) expected.
    pub fn contains(&self, key: i64) -> bool {
        matches!(self.probe(key), Probe::Found(_))
    }

    /// Removes `key`, leaving a tombstone (never an empty slot) so that
    /// probes for keys further along the run still work. Returns whether the
    /// key was present. O(1) expected.
    pub fn remove(&mut self, key: i64) -> bool {
        match self.probe(key) {
            Probe::Found(index) => {
                self.slots[index] = Slot::Tombstone;
                self.tombstones += 1;
                self.len -= 1;
                true
            }
            Probe::Absent { .. } => false,
        }
    }

    /// All keys, ascending. O(n log n).
    pub fn keys(&self) -> Vec<i64> {
        let mut keys: Vec<i64> = self.entries().map(|(k, _)| k).collect();
        keys.sort_unstable();
        keys
    }

    /// Live entries in slot order.
    fn entries(&self) -> impl Iterator<Item = (i64, &V)> + '_ {
        self.slots.iter().filter_map(|slot| match slot {
            Slot::Occupied(k, v) => Some((*k, v)),
            _ => None,
        })
    }

    /// Walks the probe sequence of `key` until it finds the key or an empty
    /// slot. Terminates because the load-factor rule keeps an empty slot.
    fn probe(&self, key: i64) -> Probe {
        let capacity = self.capacity();
        let mut index = bucket(key, capacity);
        let mut tombstone = None;
        loop {
            match &self.slots[index] {
                Slot::Empty => {
                    return Probe::Absent {
                        empty: index,
                        tombstone,
                    }
                }
                Slot::Tombstone => {
                    tombstone.get_or_insert(index);
                }
                Slot::Occupied(k, _) if *k == key => return Probe::Found(index),
                Slot::Occupied(..) => {}
            }
            index = (index + 1) % capacity;
        }
    }

    /// Re-inserts every live entry (old slots in order) into `capacity`
    /// all-empty slots, dropping the tombstones. O(n).
    fn rebuild(&mut self, capacity: usize) {
        let old = std::mem::replace(&mut self.slots, Self::empty_slots(capacity));
        self.tombstones = 0;
        for slot in old {
            if let Slot::Occupied(key, value) = slot {
                self.store_in_first_empty(key, value);
            }
        }
    }

    /// Puts a key known to be absent into the first empty slot of its probe
    /// sequence (used only on a table without tombstones).
    fn store_in_first_empty(&mut self, key: i64, value: V) {
        let capacity = self.capacity();
        let mut index = bucket(key, capacity);
        while !matches!(self.slots[index], Slot::Empty) {
            index = (index + 1) % capacity;
        }
        self.slots[index] = Slot::Occupied(key, value);
    }

    fn empty_slots(capacity: usize) -> Vec<Slot<V>> {
        (0..capacity).map(|_| Slot::Empty).collect()
    }
}

impl<V: Clone> LinearProbingHashTable<V> {
    /// All `(key, value)` pairs sorted by key. O(n log n).
    pub fn items(&self) -> Vec<(i64, V)> {
        let mut items: Vec<(i64, V)> = self.entries().map(|(k, v)| (k, v.clone())).collect();
        items.sort_unstable_by_key(|(k, _)| *k);
        items
    }
}

impl<V> FromIterator<(i64, V)> for LinearProbingHashTable<V> {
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

    fn empty_slots<V>(table: &LinearProbingHashTable<V>) -> usize {
        table
            .slots
            .iter()
            .filter(|s| matches!(s, Slot::Empty))
            .count()
    }

    #[test]
    fn empty_table() {
        let mut table: LinearProbingHashTable<i32> = LinearProbingHashTable::new();
        assert!(table.is_empty());
        assert_eq!(table.capacity(), 8);
        assert_eq!(table.get(3), None);
        assert!(!table.remove(3));
        assert!(table.keys().is_empty());
    }

    #[test]
    fn remove_leaves_tombstone_not_empty() {
        let mut table: LinearProbingHashTable<i64> =
            [1, 9, 17].map(|k| (k, k)).into_iter().collect();
        assert!(table.remove(9));
        assert!(matches!(table.slots[2], Slot::Tombstone));
        assert_eq!(table.get(17), Some(&17));
        assert!(!table.contains(9));
        // The tombstone is reused by the next new key of the cluster.
        assert!(table.put(25, 25));
        assert!(matches!(table.slots[2], Slot::Occupied(25, _)));
        assert_eq!(table.tombstones, 0);
    }

    #[test]
    fn negative_keys_use_floored_modulo() {
        let mut table = LinearProbingHashTable::new();
        table.put(-1, "minus one");
        assert!(matches!(table.slots[7], Slot::Occupied(-1, _)));
        // -9 also belongs in slot 7; the probe wraps to slot 0.
        table.put(-9, "minus nine");
        assert!(matches!(table.slots[0], Slot::Occupied(-9, _)));
        assert_eq!(table.get(-9), Some(&"minus nine"));
    }

    #[test]
    fn tombstones_count_toward_the_load_factor() {
        let mut table = LinearProbingHashTable::new();
        // Churn: insert and delete many distinct keys while keeping at most
        // two live. Without the rule the table would fill with tombstones
        // and a miss would probe forever.
        for key in 0..200 {
            table.put(key, ());
            if key >= 2 {
                table.remove(key - 2);
            }
            assert!(empty_slots(&table) * 4 >= table.capacity());
        }
        assert_eq!(table.capacity(), 8, "same-size rebuilds only");
        assert_eq!(table.keys(), vec![198, 199]);
        assert!(!table.contains(-5));
    }

    #[test]
    fn grows_with_live_keys_like_chaining() {
        let mut table = LinearProbingHashTable::new();
        for key in 0..13 {
            table.put(key * 8, key); // every key collides at capacity 8
        }
        assert_eq!(table.capacity(), 32);
        assert_eq!(table.len(), 13);
        for key in 0..13 {
            assert_eq!(table.get(key * 8), Some(&key));
        }
    }

    #[test]
    fn update_does_not_grow_or_double_count() {
        let mut table: LinearProbingHashTable<i32> = (0..6).map(|k| (k, 0)).collect();
        assert!(!table.put(5, 1));
        assert!(!table.put(5, 2));
        assert_eq!((table.len(), table.capacity()), (6, 8));
        assert_eq!(table.items()[5], (5, 2));
    }
}
