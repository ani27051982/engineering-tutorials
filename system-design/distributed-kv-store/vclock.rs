//! Vector clocks: telling "newer" apart from "concurrent".
//!
//! A vector clock is a counter per node that has coordinated a write of the
//! value: `{a:2, b:1}` means "this version includes a's first two writes and
//! b's first". Comparing two clocks entry by entry gives one of four answers:
//!
//! * every entry of X <= Y's, and they differ: X happened **before** Y, so Y
//!   may replace X;
//! * the reverse: X happened **after** Y;
//! * all entries equal: the **same** version (stored on several replicas);
//! * some entries bigger, some smaller: the versions are **concurrent**.
//!   Neither write saw the other, so the store must keep both (*siblings*)
//!   and let the next reader merge them. A wall-clock "last writer wins"
//!   rule would silently drop one of them.
//!
//! The clock travels with the value: a read returns the merged clock as an
//! opaque *context*, and the client's next write sends it back so the store
//! knows which versions that write supersedes (Dynamo paper, section 4.4).
//!
//! The text form is `a:2,b:1` (entries sorted by node, empty clock = "").
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;
use std::fmt;

/// How two vector clocks relate.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Causality {
    /// Same clock.
    Equal,
    /// The left clock happened before the right one (right descends left).
    Before,
    /// The left clock happened after the right one (left descends right).
    After,
    /// Neither descends the other: concurrent writes.
    Concurrent,
}

/// A vector clock: node name -> number of writes that node coordinated.
/// Missing entries are zero. The derived `Ord` only lists siblings in a
/// stable order; it says nothing about causality (use [`VClock::compare`]).
#[derive(Debug, Clone, Default, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub struct VClock(BTreeMap<String, u64>);

/// Why a clock's text form could not be parsed.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParseClockError(pub String);

impl fmt::Display for ParseClockError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "bad vector clock: {}", self.0)
    }
}

impl std::error::Error for ParseClockError {}

impl VClock {
    /// The empty clock (no writes seen).
    pub fn new() -> Self {
        VClock(BTreeMap::new())
    }

    /// A clock from `(node, counter)` pairs; zero counters are dropped.
    pub fn from_entries(entries: &[(&str, u64)]) -> Self {
        let mut c = VClock::new();
        for (n, v) in entries {
            if *v > 0 {
                c.0.insert(n.to_string(), *v);
            }
        }
        c
    }

    /// The counter for `node` (0 if absent).
    pub fn get(&self, node: &str) -> u64 {
        self.0.get(node).copied().unwrap_or(0)
    }

    /// Set the counter for `node` (0 removes the entry).
    pub fn set(&mut self, node: &str, value: u64) {
        if value == 0 {
            self.0.remove(node);
        } else {
            self.0.insert(node.to_string(), value);
        }
    }

    /// Add one to `node`'s counter: the coordinator's step on every write.
    pub fn increment(&mut self, node: &str) {
        *self.0.entry(node.to_string()).or_insert(0) += 1;
    }

    /// Entry-wise maximum: a clock that descends both inputs.
    pub fn merge(&self, other: &VClock) -> VClock {
        let mut out = self.clone();
        for (n, &v) in &other.0 {
            let e = out.0.entry(n.clone()).or_insert(0);
            *e = (*e).max(v);
        }
        out
    }

    /// Whether this clock has seen everything `other` has (`self >= other`
    /// entry by entry, equal included).
    pub fn descends(&self, other: &VClock) -> bool {
        other.0.iter().all(|(n, &v)| self.get(n) >= v)
    }

    /// How `self` relates to `other`.
    pub fn compare(&self, other: &VClock) -> Causality {
        match (self.descends(other), other.descends(self)) {
            (true, true) => Causality::Equal,
            (true, false) => Causality::After,
            (false, true) => Causality::Before,
            (false, false) => Causality::Concurrent,
        }
    }

    /// Whether the clock is empty.
    pub fn is_empty(&self) -> bool {
        self.0.is_empty()
    }

    /// The entries in node order.
    pub fn entries(&self) -> impl Iterator<Item = (&str, u64)> {
        self.0.iter().map(|(n, v)| (n.as_str(), *v))
    }

    /// Parse the text form `a:2,b:1` (whitespace around items allowed,
    /// empty string = empty clock). Node names may not contain `:` or `,`.
    pub fn parse(s: &str) -> Result<Self, ParseClockError> {
        let mut c = VClock::new();
        for item in s.split(',').map(str::trim).filter(|i| !i.is_empty()) {
            let (n, v) = item
                .split_once(':')
                .ok_or_else(|| ParseClockError(format!("{item:?} has no ':'")))?;
            let n = n.trim();
            if n.is_empty() {
                return Err(ParseClockError(format!("{item:?} has no node name")));
            }
            let v: u64 = v
                .trim()
                .parse()
                .map_err(|_| ParseClockError(format!("{item:?} has a bad counter")))?;
            if c.0.contains_key(n) {
                return Err(ParseClockError(format!("node {n:?} appears twice")));
            }
            c.set(n, v);
        }
        Ok(c)
    }
}

impl fmt::Display for VClock {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let parts: Vec<String> = self.0.iter().map(|(n, v)| format!("{n}:{v}")).collect();
        f.write_str(&parts.join(","))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn vc(e: &[(&str, u64)]) -> VClock {
        VClock::from_entries(e)
    }

    #[test]
    fn compare_all_four_cases() {
        let a1 = vc(&[("a", 1)]);
        let a2 = vc(&[("a", 2)]);
        let a1b1 = vc(&[("a", 1), ("b", 1)]);
        let a2c1 = vc(&[("a", 2), ("c", 1)]);
        assert_eq!(a1.compare(&a1.clone()), Causality::Equal);
        assert_eq!(a1.compare(&a2), Causality::Before);
        assert_eq!(a2.compare(&a1), Causality::After);
        assert_eq!(a1b1.compare(&a2c1), Causality::Concurrent);
        assert_eq!(VClock::new().compare(&a1), Causality::Before);
        assert_eq!(VClock::new().compare(&VClock::new()), Causality::Equal);
    }

    #[test]
    fn merge_descends_both_and_increment_moves_past() {
        let x = vc(&[("a", 2), ("b", 1)]);
        let y = vc(&[("a", 1), ("c", 3)]);
        let mut m = x.merge(&y);
        assert_eq!(m, vc(&[("a", 2), ("b", 1), ("c", 3)]));
        assert!(m.descends(&x) && m.descends(&y));
        m.increment("b");
        assert_eq!(m.compare(&x), Causality::After);
        assert_eq!(m.get("b"), 2);
        assert_eq!(m.get("zzz"), 0);
    }

    #[test]
    fn text_round_trip_and_errors() {
        let c = vc(&[("b", 1), ("a", 2)]);
        assert_eq!(c.to_string(), "a:2,b:1");
        assert_eq!(VClock::parse("a:2,b:1").unwrap(), c);
        assert_eq!(VClock::parse(" b : 1 , a:2 ").unwrap(), c);
        assert_eq!(VClock::parse("").unwrap(), VClock::new());
        assert_eq!(
            VClock::parse("a:0").unwrap(),
            VClock::new(),
            "zero entries are dropped"
        );
        for bad in ["a", "a:x", ":1", "a:1,a:2", "a:-1"] {
            assert!(VClock::parse(bad).is_err(), "{bad}");
        }
    }

    #[test]
    fn set_zero_removes_and_entries_are_sorted() {
        let mut c = vc(&[("c", 1), ("a", 1)]);
        c.set("c", 0);
        assert_eq!(c.entries().collect::<Vec<_>>(), vec![("a", 1)]);
        assert!(!c.is_empty());
        c.set("a", 0);
        assert!(c.is_empty());
    }
}
