//! Conflict-free replicated data types: a G-counter and an observed-remove
//! set (OR-set, the "add wins" variant without tombstones, ORSWOT).
//!
//! Both are *state-based*: a replica applies an operation to its own state
//! and ships the whole state; the receiver merges. `merge` is commutative,
//! associative and idempotent, so it does not matter in which order, how
//! often or through which replicas states arrive: every replica that has
//! seen the same updates holds the same value. That is exactly what an AP
//! store needs during a partition, where both sides keep accepting writes.
//!
//! * [`GCounter`]: one entry per node; a node only ever increments its own
//!   entry; merge takes the maximum per entry; the value is the sum.
//!   Increments made on both sides of a partition are all kept (with
//!   last-writer-wins on a plain number, one side's increments are lost).
//! * [`OrSet`]: every add is tagged with a unique *dot* `(node, counter)`.
//!   A remove deletes the dots it has *observed*, so a concurrent add (a dot
//!   the remover never saw) survives the merge: add wins. A context (the
//!   highest counter seen per node) records which dots a state has seen, so
//!   a merge can tell "removed here" from "not yet seen here" without
//!   keeping tombstones. A plain set merged by union cannot tell the two
//!   apart, which is why removed items come back in the vector-clock
//!   shopping cart of example 4.
//!
//! Author: Animesh Kumar Dubey

use std::collections::{BTreeMap, BTreeSet};

/// A grow-only counter: one non-decreasing entry per node.
#[derive(Debug, Clone, Default, PartialEq, Eq, Hash)]
pub struct GCounter {
    entries: BTreeMap<u32, u64>,
}

impl GCounter {
    /// An empty counter (value 0).
    pub fn new() -> Self {
        Self::default()
    }

    /// Add `n` on behalf of `node` (only `node` may change its own entry).
    pub fn increment(&mut self, node: u32, n: u64) {
        *self.entries.entry(node).or_insert(0) += n;
    }

    /// The counter's value: the sum of every node's entry.
    pub fn value(&self) -> u64 {
        self.entries.values().sum()
    }

    /// Join with another state: the maximum of each entry.
    pub fn merge(&mut self, other: &GCounter) {
        for (&node, &v) in &other.entries {
            let e = self.entries.entry(node).or_insert(0);
            *e = (*e).max(v);
        }
    }

    /// The per-node entries (node, count), in node order.
    pub fn entries(&self) -> Vec<(u32, u64)> {
        self.entries.iter().map(|(&k, &v)| (k, v)).collect()
    }
}

/// A unique tag for one add: the node that made it and that node's counter.
pub type Dot = (u32, u64);

/// An observed-remove set of strings without tombstones (ORSWOT).
#[derive(Debug, Clone, Default, PartialEq, Eq, Hash)]
pub struct OrSet {
    /// Element -> the dots of the adds that currently support it.
    entries: BTreeMap<String, BTreeSet<Dot>>,
    /// The highest counter seen from each node (every dot up to it is known).
    context: BTreeMap<u32, u64>,
}

impl OrSet {
    /// An empty set.
    pub fn new() -> Self {
        Self::default()
    }

    fn seen(&self, d: &Dot) -> bool {
        self.context.get(&d.0).is_some_and(|&c| c >= d.1)
    }

    /// Add `elem` on behalf of `node`: a fresh dot replaces the dots this
    /// state has observed for the element.
    pub fn add(&mut self, node: u32, elem: &str) -> Dot {
        let c = self.context.entry(node).or_insert(0);
        *c += 1;
        let dot = (node, *c);
        self.entries.insert(elem.to_string(), BTreeSet::from([dot]));
        dot
    }

    /// Remove `elem`: drop every dot this state has observed for it. An add
    /// made concurrently elsewhere (an unseen dot) will survive a merge.
    pub fn remove(&mut self, elem: &str) -> bool {
        self.entries.remove(elem).is_some()
    }

    /// Is `elem` in the set?
    pub fn contains(&self, elem: &str) -> bool {
        self.entries.contains_key(elem)
    }

    /// Every element with each dot that supports it, in a stable order.
    pub fn tagged(&self) -> impl Iterator<Item = (&str, Dot)> {
        self.entries
            .iter()
            .flat_map(|(e, dots)| dots.iter().map(move |d| (e.as_str(), *d)))
    }

    /// The highest counter seen from each node.
    pub fn context(&self) -> &BTreeMap<u32, u64> {
        &self.context
    }

    /// The elements, sorted.
    pub fn elements(&self) -> Vec<String> {
        self.entries.keys().cloned().collect()
    }

    /// Join with another state. A dot survives if both sides have it, or
    /// one side has it and the other has not seen it yet; a dot one side has
    /// seen but no longer holds was removed there, so it goes.
    pub fn merge(&mut self, other: &OrSet) {
        let mut out: BTreeMap<String, BTreeSet<Dot>> = BTreeMap::new();
        let keys: BTreeSet<&String> = self.entries.keys().chain(other.entries.keys()).collect();
        let empty = BTreeSet::new();
        for k in keys {
            let a = self.entries.get(k).unwrap_or(&empty);
            let b = other.entries.get(k).unwrap_or(&empty);
            let mut keep = BTreeSet::new();
            for d in a {
                if b.contains(d) || !other.seen(d) {
                    keep.insert(*d);
                }
            }
            for d in b {
                if a.contains(d) || !self.seen(d) {
                    keep.insert(*d);
                }
            }
            if !keep.is_empty() {
                out.insert(k.clone(), keep);
            }
        }
        for (&node, &c) in &other.context {
            let e = self.context.entry(node).or_insert(0);
            *e = (*e).max(c);
        }
        self.entries = out;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn gcounter_keeps_increments_from_both_sides() {
        let mut east = GCounter::new();
        let mut west = GCounter::new();
        for _ in 0..30 {
            east.increment(0, 1);
        }
        for _ in 0..20 {
            west.increment(3, 1);
        }
        let mut a = east.clone();
        a.merge(&west);
        let mut b = west.clone();
        b.merge(&east);
        assert_eq!((a.value(), b.value()), (50, 50));
        // Idempotent: merging again (a duplicated message) changes nothing.
        a.merge(&west);
        a.merge(&a.clone());
        assert_eq!(a, b);
        assert_eq!(a.entries(), vec![(0, 30), (3, 20)]);
    }

    #[test]
    fn orset_add_wins_over_a_concurrent_remove() {
        let mut base = OrSet::new();
        base.add(0, "milk");
        base.add(0, "eggs");
        let mut east = base.clone();
        let mut west = base.clone();
        // During a partition: east removes milk and adds apple; west adds
        // cheese and removes eggs, and also re-adds milk (a new dot).
        east.remove("milk");
        east.add(0, "apple");
        west.add(3, "cheese");
        west.remove("eggs");
        let mut a = east.clone();
        a.merge(&west);
        let mut b = west.clone();
        b.merge(&east);
        assert_eq!(a, b);
        assert_eq!(a.elements(), vec!["apple", "cheese"]);
        // A concurrent re-add survives the other side's remove.
        let mut w2 = base.clone();
        w2.add(3, "milk");
        let mut e2 = base.clone();
        e2.remove("milk");
        e2.merge(&w2);
        assert!(e2.contains("milk"));
    }

    #[test]
    fn orset_merge_is_commutative_associative_idempotent() {
        let mut x = OrSet::new();
        x.add(1, "a");
        x.add(1, "b");
        let mut y = x.clone();
        y.remove("a");
        y.add(2, "c");
        let mut z = x.clone();
        z.add(3, "a");
        z.remove("b");
        let merge = |p: &OrSet, q: &OrSet| {
            let mut r = p.clone();
            r.merge(q);
            r
        };
        assert_eq!(merge(&merge(&x, &y), &z), merge(&x, &merge(&y, &z)));
        assert_eq!(merge(&y, &z), merge(&z, &y));
        assert_eq!(merge(&y, &y), y);
        // "a" was re-added concurrently by node 3: it stays; "b" was removed
        // after being seen: it goes.
        assert_eq!(merge(&merge(&x, &y), &z).elements(), vec!["a", "c"]);
    }
}
