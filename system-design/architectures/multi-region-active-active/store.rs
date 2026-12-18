//! What one region stores: a map from key to a [`Record`] that knows how to
//! merge with the same key's record from another region.
//!
//! Three kinds of record:
//!
//! * [`Reg`]: a last-writer-wins register. The write with the larger
//!   [`Ts`] wins; the other is discarded without a trace. That is the lost
//!   update: two regions each add 1 to a counter stored as a register and
//!   the result goes up by 1.
//! * [`PnCounter`]: a CRDT counter. Each region only ever raises its own
//!   slot (one slot for increments, one for decrements), merge takes the
//!   maximum per slot, and the value is the sum. Increments made anywhere,
//!   in any order, any number of times, add up exactly.
//! * [`OrSet`]: an observed-remove set CRDT. Every add carries a unique tag;
//!   a remove deletes only the tags it has seen. A concurrent add (with a
//!   tag the remover had not seen) survives: "add wins".
//!
//! Every merge is commutative, associative and idempotent, so replication
//! can deliver records late, twice or out of order, and anti-entropy can
//! swap whole records, and every region still ends with the same state.
//!
//! Author: Animesh Kumar Dubey

use crate::hlc::Ts;
use crate::rng::{hash_str, mix};
use std::collections::{BTreeMap, BTreeSet};

/// Number of regions in the lesson.
pub const N: usize = 3;

/// The regions, west to east of the Pacific: index 0, 1, 2.
pub const REGION_NAMES: [&str; N] = ["ap-south", "eu-west", "us-east"];

/// The index of a region name.
pub fn region_index(name: &str) -> Option<usize> {
    REGION_NAMES.iter().position(|r| *r == name)
}

/// A last-writer-wins register (value `None` is a delete marker).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Reg {
    /// The value, or `None` once deleted.
    pub value: Option<String>,
    /// The write's timestamp (its `region` is the region that made it).
    pub ts: Ts,
    /// The sequence number of the write in its region's replication log
    /// (what a session token records).
    pub seq: u64,
}

/// A positive-negative counter CRDT: one increment and one decrement slot
/// per region.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct PnCounter {
    /// Increments made by each region.
    pub p: [u64; N],
    /// Decrements made by each region.
    pub n: [u64; N],
}

impl PnCounter {
    /// Add `delta` (may be negative) on behalf of `region`.
    pub fn add(&mut self, region: usize, delta: i64) {
        if delta >= 0 {
            self.p[region] += delta as u64;
        } else {
            self.n[region] += delta.unsigned_abs();
        }
    }

    /// The counter's value.
    pub fn value(&self) -> i64 {
        self.p.iter().sum::<u64>() as i64 - self.n.iter().sum::<u64>() as i64
    }

    /// Merge: the maximum of every slot. Returns true if anything changed.
    pub fn merge(&mut self, o: &PnCounter) -> bool {
        let before = self.clone();
        for i in 0..N {
            self.p[i] = self.p[i].max(o.p[i]);
            self.n[i] = self.n[i].max(o.n[i]);
        }
        *self != before
    }
}

/// A unique tag for one add: (region, that region's log sequence number).
pub type Tag = (u8, u64);

/// An observed-remove set CRDT with tombstones.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct OrSet {
    adds: BTreeMap<String, BTreeSet<Tag>>,
    removed: BTreeSet<Tag>,
}

impl OrSet {
    /// Add `elem` with a fresh `tag`.
    pub fn add(&mut self, elem: &str, tag: Tag) {
        if !self.removed.contains(&tag) {
            self.adds.entry(elem.to_string()).or_default().insert(tag);
        }
    }

    /// Remove `elem`: tombstone every tag of it this replica has seen.
    /// Returns how many tags were removed.
    pub fn remove(&mut self, elem: &str) -> usize {
        match self.adds.remove(elem) {
            Some(tags) => {
                let n = tags.len();
                self.removed.extend(tags);
                n
            }
            None => 0,
        }
    }

    /// Is `elem` in the set?
    pub fn contains(&self, elem: &str) -> bool {
        self.adds.get(elem).is_some_and(|t| !t.is_empty())
    }

    /// The elements, sorted.
    pub fn elements(&self) -> Vec<String> {
        self.adds
            .iter()
            .filter(|(_, t)| !t.is_empty())
            .map(|(e, _)| e.clone())
            .collect()
    }

    /// Number of tombstones kept (they grow until garbage-collected, which
    /// needs every region to have seen them).
    pub fn tombstones(&self) -> usize {
        self.removed.len()
    }

    /// Merge: union of adds and of tombstones, then drop tombstoned tags.
    pub fn merge(&mut self, o: &OrSet) -> bool {
        let before = self.clone();
        self.removed.extend(o.removed.iter().copied());
        for (e, tags) in &o.adds {
            self.adds
                .entry(e.clone())
                .or_default()
                .extend(tags.iter().copied());
        }
        let removed = &self.removed;
        for tags in self.adds.values_mut() {
            tags.retain(|t| !removed.contains(t));
        }
        self.adds.retain(|_, t| !t.is_empty());
        *self != before
    }

    fn encode(&self) -> String {
        let mut s = String::from("S|");
        for (e, tags) in &self.adds {
            for (r, q) in tags {
                s.push_str(&format!("{e}@{r}.{q},"));
            }
        }
        s.push('|');
        for (r, q) in &self.removed {
            s.push_str(&format!("{r}.{q},"));
        }
        s
    }
}

/// One key's state in one region.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Record {
    /// Last-writer-wins register.
    Reg(Reg),
    /// Counter CRDT.
    Counter(PnCounter),
    /// Set CRDT.
    Set(OrSet),
}

/// What merging a record changed.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct Merge {
    /// The stored record changed.
    pub changed: bool,
    /// Last-writer-wins threw the incoming value away because the stored
    /// one has a larger timestamp: the incoming write was concurrent with
    /// (or overtaken by) another one and is silently lost.
    pub lww_discarded: bool,
}

impl Record {
    fn rank(&self) -> u8 {
        match self {
            Record::Reg(_) => 0,
            Record::Counter(_) => 1,
            Record::Set(_) => 2,
        }
    }

    /// Merge `o` into `self`.
    pub fn merge(&mut self, o: &Record) -> Merge {
        match (&mut *self, o) {
            (Record::Reg(a), Record::Reg(b)) => {
                if a.ts == b.ts {
                    return Merge::default();
                }
                let differs = a.value != b.value;
                if b.ts > a.ts {
                    *a = b.clone();
                    Merge {
                        changed: true,
                        lww_discarded: false,
                    }
                } else {
                    Merge {
                        changed: false,
                        lww_discarded: differs,
                    }
                }
            }
            (Record::Counter(a), Record::Counter(b)) => Merge {
                changed: a.merge(b),
                lww_discarded: false,
            },
            (Record::Set(a), Record::Set(b)) => Merge {
                changed: a.merge(b),
                lww_discarded: false,
            },
            _ => {
                // Two kinds for one key never happens in the lesson (keys
                // are typed by name); keep the higher kind so the merge is
                // still deterministic and commutative.
                if o.rank() > self.rank() {
                    *self = o.clone();
                    Merge {
                        changed: true,
                        lww_discarded: true,
                    }
                } else {
                    Merge::default()
                }
            }
        }
    }

    /// A canonical encoding (equal records encode equally).
    pub fn encode(&self) -> String {
        match self {
            Record::Reg(r) => format!(
                "R|{}|{}|{}",
                r.value.as_deref().unwrap_or("\u{0}"),
                r.ts,
                r.seq
            ),
            Record::Counter(c) => format!("C|{:?}|{:?}", c.p, c.n),
            Record::Set(s) => s.encode(),
        }
    }

    /// A 64-bit digest of the record (what Merkle leaves hash).
    pub fn digest(&self) -> u64 {
        hash_str(&self.encode())
    }

    /// A short human-readable value: the register's value, the counter's
    /// number or the set's elements joined by commas.
    pub fn display(&self) -> Option<String> {
        match self {
            Record::Reg(r) => r.value.clone(),
            Record::Counter(c) => Some(c.value().to_string()),
            Record::Set(s) => Some(s.elements().join(",")),
        }
    }
}

/// A region's key-value state.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Store {
    map: BTreeMap<String, Record>,
}

impl Store {
    /// An empty store.
    pub fn new() -> Self {
        Store::default()
    }

    /// The record for `key`.
    pub fn get(&self, key: &str) -> Option<&Record> {
        self.map.get(key)
    }

    /// Merge `rec` into the record for `key` (inserting it if absent).
    pub fn merge(&mut self, key: &str, rec: &Record) -> Merge {
        match self.map.get_mut(key) {
            Some(cur) => cur.merge(rec),
            None => {
                self.map.insert(key.to_string(), rec.clone());
                Merge {
                    changed: true,
                    lww_discarded: false,
                }
            }
        }
    }

    /// Replace the record for `key` outright (a local write that already
    /// merged in its own state).
    pub fn put(&mut self, key: &str, rec: Record) {
        self.map.insert(key.to_string(), rec);
    }

    /// Remove `key` (only used to discard writes fenced out by a failover).
    pub fn remove(&mut self, key: &str) -> Option<Record> {
        self.map.remove(key)
    }

    /// Number of keys.
    pub fn len(&self) -> usize {
        self.map.len()
    }

    /// True when empty.
    pub fn is_empty(&self) -> bool {
        self.map.is_empty()
    }

    /// Iterate keys and records in key order.
    pub fn iter(&self) -> impl Iterator<Item = (&String, &Record)> {
        self.map.iter()
    }

    /// A digest of the whole store (equal stores have equal digests).
    pub fn digest(&self) -> u64 {
        self.map.iter().fold(0x5EED, |h, (k, r)| {
            mix(h ^ hash_str(k) ^ r.digest().rotate_left(17))
        })
    }

    /// Keys whose records differ between `self` and `o` (or exist in only
    /// one), in order: the ground truth anti-entropy is checked against.
    pub fn differing_keys(&self, o: &Store) -> Vec<String> {
        let keys: BTreeSet<&String> = self.map.keys().chain(o.map.keys()).collect();
        keys.into_iter()
            .filter(|k| self.map.get(*k) != o.map.get(*k))
            .cloned()
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn reg(v: &str, wall: u64, region: u8) -> Record {
        Record::Reg(Reg {
            value: Some(v.into()),
            ts: Ts {
                wall_us: wall,
                logical: 0,
                region,
            },
            seq: 1,
        })
    }

    #[test]
    fn lww_keeps_the_larger_timestamp_and_reports_the_discard() {
        let mut a = reg("x", 10, 0);
        let m = a.merge(&reg("y", 20, 1));
        assert_eq!((m.changed, m.lww_discarded), (true, false), "a newer write");
        assert_eq!(a.display().as_deref(), Some("y"));
        let m = a.merge(&reg("z", 15, 2));
        assert_eq!((m.changed, m.lww_discarded), (false, true));
        assert_eq!(a.merge(&reg("y", 20, 1)), Merge::default(), "idempotent");
    }

    #[test]
    fn counter_merge_is_exact_and_idempotent() {
        let (mut a, mut b, mut c) = (
            PnCounter::default(),
            PnCounter::default(),
            PnCounter::default(),
        );
        a.add(0, 5);
        b.add(1, 3);
        c.add(2, 4);
        c.add(2, -2);
        let mut x = a.clone();
        x.merge(&b);
        x.merge(&c);
        x.merge(&b);
        let mut y = c.clone();
        y.merge(&a);
        y.merge(&b);
        assert_eq!((x.value(), x.clone()), (10, y));
    }

    #[test]
    fn or_set_add_wins_over_a_concurrent_remove() {
        let mut a = OrSet::default();
        a.add("milk", (0, 1));
        let mut b = a.clone();
        assert_eq!(b.remove("milk"), 1); // b removes what it saw
        a.add("milk", (0, 2)); // concurrent re-add in a
        a.add("eggs", (0, 3));
        let mut x = a.clone();
        x.merge(&b);
        let mut y = b.clone();
        y.merge(&a);
        assert_eq!(x, y);
        assert_eq!(x.elements(), vec!["eggs", "milk"]);
        assert_eq!(x.tombstones(), 1);
        // A remove that saw both tags wins.
        y.remove("milk");
        x.merge(&y);
        assert!(!x.contains("milk"));
        // An add whose tag is already tombstoned stays removed.
        x.add("milk", (0, 2));
        assert!(!x.contains("milk"));
    }

    #[test]
    fn store_merge_digest_and_diff() {
        let mut a = Store::new();
        let mut b = Store::new();
        a.merge("k1", &reg("x", 10, 0));
        b.merge("k1", &reg("y", 20, 1));
        b.merge("k2", &Record::Counter(PnCounter::default()));
        assert_eq!(a.differing_keys(&b), vec!["k1", "k2"]);
        assert_ne!(a.digest(), b.digest());
        for (k, r) in b.clone().iter() {
            a.merge(k, r);
        }
        for (k, r) in a.clone().iter() {
            b.merge(k, r);
        }
        assert_eq!(a, b);
        assert_eq!(a.digest(), b.digest());
        assert_eq!(region_index("eu-west"), Some(1));
        assert_eq!(region_index("mars"), None);
    }
}
