//! One storage node: versioned values, siblings and hints.
//!
//! A node stores, per key, the set of versions that are not superseded by
//! another version it holds. Usually that is one version; after concurrent
//! writes it is several (*siblings*). Storing a version follows one rule,
//! the same on every replica, which is what lets replicas converge whatever
//! order updates arrive in:
//!
//! * if a held version descends (or equals) the new one, the new one is
//!   stale: ignore it;
//! * otherwise drop every held version the new one descends, and keep the
//!   new one next to whatever is left (concurrent siblings).
//!
//! A delete is a version too, a *tombstone* (`value: None`). Removing the
//! key instead would let an out-of-date replica bring it back through read
//! repair or anti-entropy. Real stores purge tombstones after a grace
//! period longer than any replica can stay away; this lesson keeps them.
//!
//! **Hints** are writes a node accepted on behalf of a replica that was
//! down (hinted handoff). They are kept apart from the node's own data, are
//! not served to reads, and are delivered when the intended node is back.
//!
//! Author: Animesh Kumar Dubey

use crate::hash::hash64;
use crate::vclock::VClock;
use std::collections::BTreeMap;

/// One version of a value: the value (`None` for a delete) and its clock.
#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct Versioned {
    /// The value, or `None` for a tombstone.
    pub value: Option<String>,
    /// The version's vector clock.
    pub clock: VClock,
}

impl Versioned {
    /// A live value.
    pub fn new(value: &str, clock: VClock) -> Self {
        Versioned {
            value: Some(value.to_string()),
            clock,
        }
    }

    /// A tombstone.
    pub fn tombstone(clock: VClock) -> Self {
        Versioned { value: None, clock }
    }
}

/// What storing a version did.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StoreOutcome {
    /// Stored; `replaced` older versions were dropped and `siblings`
    /// versions are now held for the key (1 = no conflict).
    Stored {
        /// Older versions the new one superseded.
        replaced: usize,
        /// Versions held for the key afterwards.
        siblings: usize,
    },
    /// Ignored: a held version already descends this one (stale or a
    /// duplicate delivery).
    Ignored,
}

/// Adds `v` to a sibling set using the storage rule above, keeping the set
/// sorted so every replica lists siblings in the same order.
pub fn add_version(set: &mut Vec<Versioned>, v: Versioned) -> StoreOutcome {
    if set.iter().any(|held| held.clock.descends(&v.clock)) {
        return StoreOutcome::Ignored;
    }
    let before = set.len();
    set.retain(|held| !v.clock.descends(&held.clock));
    let replaced = before - set.len();
    set.push(v);
    set.sort();
    StoreOutcome::Stored {
        replaced,
        siblings: set.len(),
    }
}

/// The versions that survive when all of `versions` meet: no version in
/// the result is descended by another, and equal copies appear once.
pub fn reconcile<I: IntoIterator<Item = Versioned>>(versions: I) -> Vec<Versioned> {
    let mut set = Vec::new();
    for v in versions {
        add_version(&mut set, v);
    }
    set
}

/// A digest of a key's versions, for Merkle-tree leaves: two replicas hold
/// the same versions for `key` exactly when their digests match (barring a
/// 64-bit hash collision).
pub fn digest(key: &str, versions: &[Versioned]) -> u64 {
    let mut bytes = Vec::new();
    bytes.extend_from_slice(key.as_bytes());
    for v in versions {
        bytes.push(0);
        bytes.extend_from_slice(v.clock.to_string().as_bytes());
        bytes.push(0);
        match &v.value {
            Some(s) => {
                bytes.push(b'v');
                bytes.extend_from_slice(s.as_bytes());
            }
            None => bytes.push(b't'), // a tombstone differs from every value
        }
    }
    hash64(&bytes)
}

/// A write held for a node that was down.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Hint {
    /// The replica the write was meant for.
    pub for_node: String,
    /// The key.
    pub key: String,
    /// The version to deliver.
    pub version: Versioned,
}

/// A storage node in the simulated cluster.
#[derive(Debug, Clone)]
pub struct Node {
    name: String,
    up: bool,
    data: BTreeMap<String, Vec<Versioned>>,
    hints: Vec<Hint>,
}

impl Node {
    /// An empty node that is up.
    pub fn new(name: &str) -> Self {
        Node {
            name: name.to_string(),
            up: true,
            data: BTreeMap::new(),
            hints: Vec::new(),
        }
    }

    /// The node's name.
    pub fn name(&self) -> &str {
        &self.name
    }

    /// Whether the node answers requests.
    pub fn is_up(&self) -> bool {
        self.up
    }

    /// Crash or recover the node. A crash keeps the data (it is on disk);
    /// see [`Node::wipe`] for losing it.
    pub fn set_up(&mut self, up: bool) {
        self.up = up;
    }

    /// Lose every key and hint (a replaced disk). Anti-entropy rebuilds it.
    pub fn wipe(&mut self) {
        self.data.clear();
        self.hints.clear();
    }

    /// Store one version of `key` (see the module docs for the rule).
    pub fn store(&mut self, key: &str, v: Versioned) -> StoreOutcome {
        add_version(self.data.entry(key.to_string()).or_default(), v)
    }

    /// The versions held for `key` (empty if none).
    pub fn versions(&self, key: &str) -> Vec<Versioned> {
        self.data.get(key).cloned().unwrap_or_default()
    }

    /// The highest counter `coordinator` has in any held version of `key`.
    /// A coordinator starts its next write above it so that a write sent
    /// without a context can never be mistaken for an old version.
    pub fn counter_for(&self, key: &str, coordinator: &str) -> u64 {
        self.data.get(key).map_or(0, |vs| {
            vs.iter()
                .map(|v| v.clock.get(coordinator))
                .max()
                .unwrap_or(0)
        })
    }

    /// Keys held, in order.
    pub fn keys(&self) -> impl Iterator<Item = &String> {
        self.data.keys()
    }

    /// Number of keys held (tombstones included).
    pub fn len(&self) -> usize {
        self.data.len()
    }

    /// Whether the node holds no keys.
    pub fn is_empty(&self) -> bool {
        self.data.is_empty()
    }

    /// Keep a write for `for_node`, which is down.
    pub fn add_hint(&mut self, hint: Hint) {
        self.hints.push(hint);
    }

    /// Hints waiting to be delivered.
    pub fn hints(&self) -> &[Hint] {
        &self.hints
    }

    /// Remove and return the hints whose target satisfies `deliverable`,
    /// keeping the others in order.
    pub fn take_hints(&mut self, mut deliverable: impl FnMut(&str) -> bool) -> Vec<Hint> {
        let (go, stay): (Vec<Hint>, Vec<Hint>) =
            self.hints.drain(..).partition(|h| deliverable(&h.for_node));
        self.hints = stay;
        go
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn vc(e: &[(&str, u64)]) -> VClock {
        VClock::from_entries(e)
    }

    #[test]
    fn newer_replaces_older_and_stale_is_ignored() {
        let mut n = Node::new("a");
        assert_eq!(
            n.store("k", Versioned::new("v1", vc(&[("a", 1)]))),
            StoreOutcome::Stored {
                replaced: 0,
                siblings: 1
            }
        );
        assert_eq!(
            n.store("k", Versioned::new("v2", vc(&[("a", 2)]))),
            StoreOutcome::Stored {
                replaced: 1,
                siblings: 1
            }
        );
        assert_eq!(
            n.store("k", Versioned::new("v1", vc(&[("a", 1)]))),
            StoreOutcome::Ignored
        );
        assert_eq!(
            n.store("k", Versioned::new("v2", vc(&[("a", 2)]))),
            StoreOutcome::Ignored,
            "duplicate delivery"
        );
        assert_eq!(n.versions("k"), vec![Versioned::new("v2", vc(&[("a", 2)]))]);
    }

    #[test]
    fn concurrent_versions_become_siblings_and_a_merge_replaces_both() {
        let mut n = Node::new("a");
        n.store("k", Versioned::new("x", vc(&[("a", 2)])));
        assert_eq!(
            n.store("k", Versioned::new("y", vc(&[("a", 1), ("b", 1)]))),
            StoreOutcome::Stored {
                replaced: 0,
                siblings: 2
            }
        );
        let merged = vc(&[("a", 3), ("b", 1)]);
        assert_eq!(
            n.store("k", Versioned::new("xy", merged.clone())),
            StoreOutcome::Stored {
                replaced: 2,
                siblings: 1
            }
        );
        assert_eq!(n.versions("k")[0].clock, merged);
    }

    #[test]
    fn reconcile_dedupes_and_keeps_only_maximal_versions() {
        let a = Versioned::new("x", vc(&[("a", 2)]));
        let b = Versioned::new("y", vc(&[("a", 1), ("b", 1)]));
        let old = Versioned::new("o", vc(&[("a", 1)]));
        let out = reconcile(vec![old, a.clone(), b.clone(), a.clone(), b.clone()]);
        assert_eq!(out, vec![a, b]);
        assert!(reconcile(Vec::new()).is_empty());
    }

    #[test]
    fn tombstones_are_versions_and_digest_tells_them_apart() {
        let mut n = Node::new("a");
        n.store("k", Versioned::new("v", vc(&[("a", 1)])));
        n.store("k", Versioned::tombstone(vc(&[("a", 2)])));
        assert_eq!(n.versions("k"), vec![Versioned::tombstone(vc(&[("a", 2)]))]);
        assert_eq!(
            n.store("k", Versioned::new("v", vc(&[("a", 1)]))),
            StoreOutcome::Ignored,
            "no resurrection"
        );
        let t = digest("k", &n.versions("k"));
        assert_ne!(t, digest("k", &[Versioned::new("", vc(&[("a", 2)]))]));
        assert_ne!(t, digest("k2", &n.versions("k")));
        assert_eq!(t, digest("k", &[Versioned::tombstone(vc(&[("a", 2)]))]));
    }

    #[test]
    fn counter_for_hints_and_wipe() {
        let mut n = Node::new("a");
        assert!(n.is_empty());
        n.store("k", Versioned::new("x", vc(&[("a", 4), ("b", 1)])));
        n.store("k", Versioned::new("y", vc(&[("a", 2), ("b", 3)])));
        assert_eq!(
            (
                n.counter_for("k", "a"),
                n.counter_for("k", "b"),
                n.counter_for("k", "c")
            ),
            (4, 3, 0)
        );
        assert_eq!(n.counter_for("missing", "a"), 0);
        for t in ["b", "c", "b"] {
            n.add_hint(Hint {
                for_node: t.into(),
                key: "k".into(),
                version: Versioned::new("h", vc(&[("a", 9)])),
            });
        }
        let taken = n.take_hints(|t| t == "b");
        assert_eq!(taken.len(), 2);
        assert_eq!(n.hints().len(), 1);
        assert_eq!(n.hints()[0].for_node, "c");
        assert_eq!((n.len(), n.keys().count()), (1, 1));
        n.set_up(false);
        assert!(!n.is_up());
        n.wipe();
        assert!(n.is_empty() && n.hints().is_empty());
        assert_eq!(n.name(), "a");
    }
}
