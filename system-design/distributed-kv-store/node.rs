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
//! repair or anti-entropy. Tombstones are purged by the storage engine's
//! compaction once a grace period longer than any replica can stay away
//! has passed (see [`crate::engine`]).
//!
//! **Hints** are writes a node accepted on behalf of a replica that was
//! down (hinted handoff). They are kept apart from the node's own data, are
//! not served to reads, and are delivered when the intended node is back.
//!
//! **Storage.** Each node keeps its data in its own LSM storage engine
//! ([`crate::engine`]): a write appends the key's new sibling set to the
//! write-ahead log and the memtable, flushes become SSTables, and
//! compaction merges them. A crash ([`Node::crash`]) loses the memtable;
//! the restart replays the log, so every acknowledged write survives
//! (unless group commit was configured, see the engine docs). Hints are a
//! plain list that a simulated crash leaves alone, because they count as
//! acknowledged copies; a real node must keep them in a hint log on disk.
//! The engine purges tombstones after its grace period (10 days by
//! default, never reached in the examples, which keep virtual time at 0).
//!
//! Author: Animesh Kumar Dubey

use crate::engine::{Engine, EngineConfig, Recovery};
use crate::hash::hash64;
use crate::vclock::VClock;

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
    crashed: bool,
    generation: u64,
    engine: Engine,
    hints: Vec<Hint>,
    last_recovery: Option<Recovery>,
}

impl Node {
    /// An empty node that is up, with the default storage engine.
    pub fn new(name: &str) -> Self {
        Node::with_storage(name, EngineConfig::default())
    }

    /// An empty node that is up, with this storage engine configuration.
    pub fn with_storage(name: &str, cfg: EngineConfig) -> Self {
        Node::with_generation(name, cfg, 1)
    }

    /// [`Node::with_storage`] for a name that was used before: `generation`
    /// must be above every generation the name has had.
    pub fn with_generation(name: &str, cfg: EngineConfig, generation: u64) -> Self {
        Node {
            name: name.to_string(),
            up: true,
            crashed: false,
            generation,
            engine: Engine::new(cfg),
            hints: Vec::new(),
            last_recovery: None,
        }
    }

    /// The node's name.
    pub fn name(&self) -> &str {
        &self.name
    }

    /// How often the node has started over with a disk that may have
    /// forgotten writes it coordinated (1 = never). The cluster's membership
    /// keeps it, not the node's own disk; Cassandra's gossip has such a
    /// generation too.
    pub fn generation(&self) -> u64 {
        self.generation
    }

    /// The name this node signs its writes with in vector clocks: its own,
    /// or `name~2`, `name~3`, ... once it has forgotten counters. Reusing an
    /// old counter would give a new write the clock of an old one, and the
    /// replicas that still know the old one would ignore the new one.
    pub fn clock_name(&self) -> String {
        match self.generation {
            1 => self.name.clone(),
            g => format!("{}~{g}", self.name),
        }
    }

    /// Whether the node answers requests.
    pub fn is_up(&self) -> bool {
        self.up
    }

    /// Stop or restart the node. Stopping keeps everything (a clean
    /// shutdown or a network partition: the data is on disk). Restarting a
    /// node that [crashed](Node::crash) first replays its write-ahead log.
    pub fn set_up(&mut self, up: bool) {
        if up && self.crashed {
            let rec = self.engine.recover();
            // Group commit or a damaged log can lose writes this node
            // coordinated and the other replicas hold.
            if self.engine.config().wal_sync_every > 1 || rec.damage.is_some() {
                self.generation += 1;
            }
            self.last_recovery = Some(rec);
            self.crashed = false;
        }
        self.up = up;
    }

    /// The process dies: the node goes down and its memtable is lost. The
    /// WAL keeps what was synced plus `keep_unsynced` bytes (a value that
    /// cuts a record is a torn write). [`Node::set_up`] recovers it.
    pub fn crash(&mut self, keep_unsynced: usize) {
        self.engine.crash(keep_unsynced);
        self.crashed = true;
        self.up = false;
    }

    /// The process dies while logging a write of `v` to `key`: only
    /// `persisted` bytes of the log record reach the disk.
    pub fn crash_during_store(&mut self, key: &str, v: Versioned, persisted: usize) {
        let mut set = self.versions(key);
        add_version(&mut set, v);
        self.engine.crash_during_put(key, set, persisted);
        self.crashed = true;
        self.up = false;
    }

    /// Whether the node crashed and has not restarted yet.
    pub fn crashed(&self) -> bool {
        self.crashed
    }

    /// What the last restart after a crash found in the WAL.
    pub fn last_recovery(&self) -> Option<&Recovery> {
        self.last_recovery.as_ref()
    }

    /// Lose every key and hint (a replaced disk). Anti-entropy rebuilds it.
    /// The clock on the wall goes on, and the node signs its next writes as
    /// a new generation, because it no longer knows its old counters.
    pub fn wipe(&mut self) {
        let now = self.engine.now();
        self.engine = Engine::new(self.engine.config().clone());
        self.engine.set_now(now);
        self.generation += 1;
        self.hints.clear();
        self.crashed = false;
    }

    /// Store one version of `key` (see the module docs for the rule). The
    /// new sibling set is written to the storage engine only if it changed.
    pub fn store(&mut self, key: &str, v: Versioned) -> StoreOutcome {
        let mut set = self.versions(key);
        let out = add_version(&mut set, v);
        if let StoreOutcome::Stored { .. } = out {
            self.engine.put(key, set);
        }
        out
    }

    /// The versions held for `key` (empty if none).
    pub fn versions(&self, key: &str) -> Vec<Versioned> {
        self.engine.get(key).unwrap_or_default()
    }

    /// The highest counter `node` has in any held version of `key`.
    pub fn counter_for(&self, key: &str, node: &str) -> u64 {
        self.versions(key)
            .iter()
            .map(|v| v.clock.get(node))
            .max()
            .unwrap_or(0)
    }

    /// The highest counter this node can have given to a write of `key`:
    /// from the versions it holds and from the entries its storage engine
    /// has dropped. The next write it coordinates goes above it, so no two
    /// writes ever share a dot.
    pub fn highest_issued(&self, key: &str) -> u64 {
        let me = self.clock_name();
        self.counter_for(key, &me).max(self.engine.forgotten(&me))
    }

    /// Keys held (tombstones included), in order.
    pub fn keys(&self) -> Vec<String> {
        self.engine.keys()
    }

    /// Number of keys held (tombstones included).
    pub fn len(&self) -> usize {
        self.engine.keys().len()
    }

    /// Whether the node holds no keys.
    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }

    /// The storage engine (stats, tables, amplification).
    pub fn engine(&self) -> &Engine {
        &self.engine
    }

    /// The storage engine, mutably (time, compaction, failure injection).
    pub fn engine_mut(&mut self) -> &mut Engine {
        &mut self.engine
    }

    /// Drop every key for which `keep` is false (cleanup after the node
    /// stops replicating some ranges). Returns the entries dropped.
    pub fn retain_keys(&mut self, keep: impl FnMut(&str) -> bool) -> usize {
        self.engine.retain(keep)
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
        self.take_hints_where(|h| deliverable(&h.for_node))
    }

    /// Remove and return the hints for which `take` is true.
    pub fn take_hints_where(&mut self, take: impl FnMut(&Hint) -> bool) -> Vec<Hint> {
        let (go, stay): (Vec<Hint>, Vec<Hint>) = self.hints.drain(..).partition(take);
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
        assert_eq!((n.len(), n.keys().len()), (1, 1));
        n.set_up(false);
        assert!(!n.is_up());
        assert_eq!((n.highest_issued("k"), n.clock_name()), (4, "a".into()));
        n.engine_mut().set_now(70);
        n.wipe();
        assert!(n.is_empty() && n.hints().is_empty());
        assert_eq!(n.name(), "a");
        assert_eq!(n.engine().now(), 70, "a new disk does not turn back time");
        assert_eq!((n.highest_issued("k"), n.clock_name()), (0, "a~2".into()));
    }
}
