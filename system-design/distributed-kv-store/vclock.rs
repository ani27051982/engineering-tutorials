//! Vector clocks with dots: telling "newer" apart from "concurrent".
//!
//! Every write gets a name of its own, a **dot**: the coordinating node and
//! that node's next counter for the key, for example `c:3`. A version's
//! clock is the set of all writes it includes: its own dot plus every write
//! its author had read. `{a:2, b:1}` means "this version includes a's first
//! two writes and b's first". Comparing two clocks gives one of four answers:
//!
//! * every write in X is also in Y, and they differ: X happened **before**
//!   Y, so Y may replace X;
//! * the reverse: X happened **after** Y;
//! * both hold the same writes: the **same** version (stored on several
//!   replicas);
//! * each holds a write the other lacks: the versions are **concurrent**.
//!   Neither write saw the other, so the store must keep both (*siblings*)
//!   and let the next reader merge them. A wall-clock "last writer wins"
//!   rule would silently drop one of them.
//!
//! **Why gaps matter.** The textbook vector clock keeps only the highest
//! counter per node, so `c:3` claims "all of c's first three writes". Two
//! clients that read `c:1` and both write through c then get `c:2` and
//! `c:3`, and `c:3` wrongly replaces `c:2`: a lost update. Here the second
//! clock is `c:1+3`, "c's first write and its third". `c:2` is not in it, so
//! the two are concurrent and both are kept. This is the idea of *dotted
//! version vectors* (Preguica et al.; Riak 2.0 uses them). As soon as a
//! reader has seen both, the gap closes and the clock is one number per
//! node again.
//!
//! The clock travels with the value: a read returns the merged clock as an
//! opaque *context*, and the client's next write sends it back so the store
//! knows which versions that write supersedes (Dynamo paper, section 4.4).
//!
//! The text form is `a:2,b:1` (entries sorted by node, empty clock = "").
//! After a gap come the counters or ranges beyond it: `c:1+3`, `c:0+4-6`.
//!
//! Author: Animesh Kumar Dubey

use std::collections::{BTreeMap, BTreeSet};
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

/// A vector clock: for each node, the counters of the writes it includes,
/// as sorted ranges `(first, last)` that neither overlap nor touch. Without
/// a gap that is the single range `(1, n)`. The derived `Ord` only lists
/// siblings in a stable order; it says nothing about causality (use
/// [`VClock::compare`]).
#[derive(Debug, Clone, Default, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub struct VClock(BTreeMap<String, Vec<(u64, u64)>>);

/// Add `first..=last` to sorted ranges, joining what overlaps or touches.
fn add_range(ranges: &mut Vec<(u64, u64)>, mut first: u64, mut last: u64) {
    ranges.retain(|&(f, l)| {
        let apart = l < first.saturating_sub(1) || f > last.saturating_add(1);
        if !apart {
            first = first.min(f);
            last = last.max(l);
        }
        apart
    });
    let at = ranges.partition_point(|&(f, _)| f < first);
    ranges.insert(at, (first, last));
}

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

    /// A clock from `(node, counter)` pairs, each meaning "that node's
    /// first `counter` writes"; zero counters are dropped.
    pub fn from_entries(entries: &[(&str, u64)]) -> Self {
        let mut c = VClock::new();
        for (n, v) in entries {
            c.set(n, *v);
        }
        c
    }

    /// The highest counter seen from `node` (0 if absent). There may be
    /// gaps below it: see [`VClock::contains`].
    pub fn get(&self, node: &str) -> u64 {
        self.0
            .get(node)
            .and_then(|r| r.last())
            .map_or(0, |&(_, last)| last)
    }

    /// Whether the clock includes `node`'s write number `counter`.
    pub fn contains(&self, node: &str, counter: u64) -> bool {
        self.0
            .get(node)
            .is_some_and(|r| r.iter().any(|&(f, l)| f <= counter && counter <= l))
    }

    /// Make the entry for `node` "its first `value` writes" (0 removes it).
    pub fn set(&mut self, node: &str, value: u64) {
        if value == 0 {
            self.0.remove(node);
        } else {
            self.0.insert(node.to_string(), vec![(1, value)]);
        }
    }

    /// Add one write, `node`'s number `counter` (from 1), and nothing below
    /// it: the coordinator's step on every write.
    pub fn add(&mut self, node: &str, counter: u64) {
        add_range(
            self.0.entry(node.to_string()).or_default(),
            counter,
            counter,
        );
    }

    /// Add `node`'s next write after the highest one seen.
    pub fn increment(&mut self, node: &str) {
        self.add(node, self.get(node).saturating_add(1));
    }

    /// Everything either clock includes: a clock that descends both.
    pub fn merge(&self, other: &VClock) -> VClock {
        let mut out = self.clone();
        for (n, ranges) in &other.0 {
            let mine = out.0.entry(n.clone()).or_default();
            for &(f, l) in ranges {
                add_range(mine, f, l);
            }
        }
        out
    }

    /// Whether this clock has seen everything `other` has (equal included).
    pub fn descends(&self, other: &VClock) -> bool {
        other.0.iter().all(|(n, theirs)| {
            let mine = self.0.get(n).map_or(&[][..], Vec::as_slice);
            // Ranges never touch, so one of ours must cover each of theirs.
            theirs
                .iter()
                .all(|&(f, l)| mine.iter().any(|&(mf, ml)| mf <= f && l <= ml))
        })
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

    /// Each node with the highest counter seen from it, in node order.
    pub fn entries(&self) -> impl Iterator<Item = (&str, u64)> {
        self.0.keys().map(|n| (n.as_str(), self.get(n)))
    }

    /// Parse the text form `a:2,b:1+3` (whitespace around items allowed,
    /// empty string = empty clock). Node names may not contain `:` or `,`.
    pub fn parse(s: &str) -> Result<Self, ParseClockError> {
        let mut c = VClock::new();
        let mut seen = BTreeSet::new();
        for item in s.split(',').map(str::trim).filter(|i| !i.is_empty()) {
            let (n, v) = item
                .split_once(':')
                .ok_or_else(|| ParseClockError(format!("{item:?} has no ':'")))?;
            let n = n.trim();
            if n.is_empty() {
                return Err(ParseClockError(format!("{item:?} has no node name")));
            }
            if !seen.insert(n) {
                return Err(ParseClockError(format!("node {n:?} appears twice")));
            }
            let ranges = parse_ranges(v.trim())
                .ok_or_else(|| ParseClockError(format!("{item:?} has a bad counter")))?;
            if !ranges.is_empty() {
                c.0.insert(n.to_string(), ranges);
            }
        }
        Ok(c)
    }
}

/// `n`, then any number of `+n` or `+first-last` in rising order with a gap
/// before each. `None` for anything else, so every clock has one text form.
fn parse_ranges(s: &str) -> Option<Vec<(u64, u64)>> {
    let number = |t: &str| -> Option<u64> {
        // `parse` alone would accept a leading '+'.
        let digits = !t.is_empty() && t.bytes().all(|b| b.is_ascii_digit());
        digits.then(|| t.parse().ok()).flatten()
    };
    let mut parts = s.split('+');
    let mut highest = number(parts.next()?)?;
    let mut out = Vec::new();
    if highest > 0 {
        out.push((1, highest));
    }
    for p in parts {
        let (first, last) = match p.split_once('-') {
            Some((f, l)) => (number(f)?, number(l)?),
            None => (number(p)?, number(p)?),
        };
        if first <= highest.checked_add(1)? || last < first {
            return None;
        }
        out.push((first, last));
        highest = last;
    }
    Some(out)
}

impl fmt::Display for VClock {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        for (i, (node, ranges)) in self.0.iter().enumerate() {
            let mut ranges = ranges.as_slice();
            let mut start = 0;
            if let Some((&(1, n), rest)) = ranges.split_first() {
                (start, ranges) = (n, rest);
            }
            write!(f, "{}{node}:{start}", if i > 0 { "," } else { "" })?;
            for &(first, last) in ranges {
                match first == last {
                    true => write!(f, "+{first}")?,
                    false => write!(f, "+{first}-{last}")?,
                }
            }
        }
        Ok(())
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
        for bad in ["a", "a:x", ":1", "a:1,a:2", "a:-1", "a:0,a:1", "a:"] {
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

    /// Two writes from the same context through one node: each clock lacks
    /// the other's dot, so neither replaces the other; a reader of both
    /// closes the gap.
    #[test]
    fn a_gap_keeps_two_writes_of_one_node_apart() {
        let read = vc(&[("c", 1)]);
        let (mut eggs, mut bread) = (read.clone(), read);
        eggs.add("c", 2);
        bread.add("c", 3);
        assert_eq!(
            (eggs.to_string(), bread.to_string()),
            ("c:2".into(), "c:1+3".into())
        );
        assert_eq!(eggs.compare(&bread), Causality::Concurrent);
        assert!(bread.contains("c", 3) && !bread.contains("c", 2));
        assert_eq!(bread.get("c"), 3, "the highest counter, gap or not");
        assert_eq!(eggs.merge(&bread), vc(&[("c", 3)]));
        let mut last = bread.clone();
        last.increment("c");
        assert_eq!(last.to_string(), "c:1+3-4");
        assert_eq!(last.compare(&bread), Causality::After);
        assert_eq!(last.compare(&eggs), Causality::Concurrent);
    }

    #[test]
    fn gaps_have_one_text_form() {
        for s in ["c:1+3", "c:0+4-6", "a:2,b:0+2+4-9", "a:2+4,b:1"] {
            assert_eq!(VClock::parse(s).unwrap().to_string(), s);
        }
        // Touching, unordered, empty or reversed ranges, and signs.
        for bad in [
            "c:1+2",
            "c:3+2",
            "c:1+",
            "c:1+5-4",
            "c:+1",
            "c:0+1",
            "c:1+3+4",
            "c:1+3-+5",
            "c:18446744073709551615+1",
            "c:18446744073709551616",
        ] {
            assert!(VClock::parse(bad).is_err(), "{bad}");
        }
    }

    /// Ranges against a plain set of (node, counter) pairs, on random clocks.
    #[test]
    fn ranges_behave_like_sets_of_writes() {
        use crate::rng::SplitMix64;
        let mut rng = SplitMix64::new(7);
        for _ in 0..2_000 {
            let mut one = || {
                let (mut c, mut set) = (VClock::new(), BTreeSet::new());
                for _ in 0..rng.below(8) {
                    let (n, v) = (["a", "b"][rng.below(2) as usize], 1 + rng.below(6));
                    c.add(n, v);
                    set.insert((n, v));
                }
                (c, set)
            };
            let ((x, sx), (y, sy)) = (one(), one());
            assert_eq!(x.descends(&y), sx.is_superset(&sy), "{x} {y}");
            assert_eq!(x == y, sx == sy);
            let (m, sm) = (x.merge(&y), &sx | &sy);
            assert!((1..=6).all(|v| m.contains("a", v) == sm.contains(&("a", v))));
            assert_eq!(VClock::parse(&m.to_string()).unwrap(), m);
        }
    }
}
