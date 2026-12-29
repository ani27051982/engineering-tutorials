//! The simulated cluster: Dynamo's read and write paths over in-process
//! nodes, with failures injected by the caller.
//!
//! "Network" calls are plain method calls, so every run is deterministic
//! and a test can stop a node between two steps. What the simulation keeps
//! from the real thing is *who talks to whom and what each node stores*,
//! which is all that the algorithms depend on.
//!
//! ## Write (`put`, `delete`)
//! 1. The coordinator is a replica of the key that is up: the first one in
//!    the preference list by default, any of them with [`Cluster::put_via`].
//! 2. It builds the new version's clock: the client's context plus one new
//!    write of its own (a *dot*), numbered above every write it has ever
//!    coordinated for the key. So the version descends exactly what the
//!    client had read, and anything else stays next to it as a sibling.
//!    A `delete` without a context deletes what the coordinator holds.
//! 3. It sends the version to the N replicas. A replica that is down is
//!    replaced by the next healthy node further round the ring, which keeps
//!    it as a **hint** for the missing replica (*sloppy quorum*, hinted
//!    handoff). Hinted copies count as acknowledgements, as in Dynamo.
//! 4. The write succeeds with at least W acknowledgements. A write that
//!    falls short is reported as failed but is *not* rolled back: the
//!    replicas that stored it keep it, as in Dynamo. Clients retry.
//!
//! ## Read (`get`)
//! 1. Every replica that is up is asked. The answer is built from the first
//!    R replies, in preference-list order (in a real network: the fastest
//!    R), so with a small R a read can return a stale version.
//! 2. The versions are reconciled with their vector clocks; concurrent ones
//!    are all returned (siblings) with one merged clock as the context.
//! 3. **Read repair**: once every reply is in, each replica that answered
//!    with less than the reconciled set is sent the missing versions.
//!
//! ## Repair
//! The caller decides when these run; a real node runs them on a timer.
//! * [`Cluster::handoff`]: nodes holding hints deliver them to their
//!   intended replicas once those are up again.
//! * [`Cluster::anti_entropy`]: two replicas compare Merkle trees over the
//!   keys they share and exchange only the differing ranges.
//!
//! ## Consistency per request
//! [`Cluster::get_at`], [`Cluster::put_at`] and [`Cluster::delete_at`] take
//! a [`Consistency`] level (`ONE`, `QUORUM`, `ALL`) that overrides R or W
//! for that one request, as Cassandra's consistency levels do.
//!
//! ## Who is "up"
//! By default the coordinator knows exactly which nodes are down (an
//! oracle, which keeps the examples simple). With
//! [`Cluster::use_failure_detector`] it knows only what a failure detector
//! told it through [`Cluster::set_suspected`]: a node that crashed but is
//! not yet suspected is still sent writes, which are lost (no ack), and
//! only a *suspected* replica gets a hint on a stand-in. That is how the
//! load simulation ([`crate::loadsim`]) drives hinted handoff from the
//! phi-accrual detector in [`crate::failure`].
//!
//! ## Membership changes
//! [`Cluster::add_node`] and [`Cluster::remove_node`] change the ring,
//! stream every key to its new replicas and drop it from nodes that no
//! longer replicate it. A node that is down during the change is left
//! alone: copies meant for it wait as hints, and what it holds for ranges
//! that moved away is passed on by the next [`Cluster::handoff`] after it
//! is back. Only a node that is up can be removed.
//!
//! Author: Animesh Kumar Dubey

use crate::engine::EngineConfig;
use crate::merkle::MerkleTree;
use crate::node::{digest, reconcile, Hint, Node, StoreOutcome, Versioned};
use crate::ring::Ring;
use crate::vclock::VClock;
use std::collections::{BTreeMap, BTreeSet};
use std::fmt;

/// Most concurrent versions one key may have. A client that never sends a
/// context adds a sibling with every write, and every read and write of the
/// key copies them all, so the coordinator refuses to add more: the client
/// has to read, merge and write with the context.
pub const MAX_SIBLINGS: usize = 32;

/// Largest counter accepted in a context for a write the coordinator does
/// not know. It leaves so much room above that counting never overflows.
pub const MAX_CONTEXT_COUNTER: u64 = u64::MAX / 2;

/// Cluster settings.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Config {
    /// Replicas per key.
    pub n: usize,
    /// Replies a read waits for.
    pub r: usize,
    /// Acknowledgements a write waits for.
    pub w: usize,
    /// Virtual nodes per physical node on the ring.
    pub vnodes: usize,
    /// Use stand-in nodes (hints) when a replica is down.
    pub hinted_handoff: bool,
    /// Repair stale replicas after each read.
    pub read_repair: bool,
    /// Merkle tree depth for anti-entropy (2^depth leaves).
    pub merkle_depth: u32,
    /// Every node's storage engine settings.
    pub storage: EngineConfig,
}

impl Default for Config {
    /// N = 3, R = 2, W = 2 (Dynamo's common setting), 64 virtual nodes,
    /// hinted handoff and read repair on, 64 Merkle leaves, the default
    /// storage engine (size-tiered compaction, fsync every write).
    fn default() -> Self {
        Config {
            n: 3,
            r: 2,
            w: 2,
            vnodes: 64,
            hinted_handoff: true,
            read_repair: true,
            merkle_depth: 6,
            storage: EngineConfig::default(),
        }
    }
}

/// A consistency level for one request: how many of the N replicas must
/// answer a read or acknowledge a write.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum Consistency {
    /// One replica: fastest, may read stale data.
    One,
    /// A majority, `N / 2 + 1`: a QUORUM read overlaps every QUORUM write.
    Quorum,
    /// Every replica: no stale reads, but one slow or down replica fails
    /// or slows the request.
    All,
}

impl Consistency {
    /// Replies or acknowledgements needed with `n` replicas.
    pub fn replicas(self, n: usize) -> usize {
        match self {
            Consistency::One => 1,
            Consistency::Quorum => n / 2 + 1,
            Consistency::All => n,
        }
    }

    /// `"one"`, `"quorum"` or `"all"`.
    pub fn name(self) -> &'static str {
        match self {
            Consistency::One => "one",
            Consistency::Quorum => "quorum",
            Consistency::All => "all",
        }
    }

    /// Parse a level name (case does not matter).
    pub fn parse(s: &str) -> Option<Self> {
        match s.to_ascii_lowercase().as_str() {
            "one" => Some(Consistency::One),
            "quorum" => Some(Consistency::Quorum),
            "all" => Some(Consistency::All),
            _ => None,
        }
    }
}

/// Why an operation failed.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum KvError {
    /// Fewer than R replicas answered, or fewer than W acknowledged.
    Quorum {
        /// `"read"` or `"write"`.
        op: &'static str,
        /// R or W.
        needed: usize,
        /// Replies or acknowledgements received.
        got: usize,
    },
    /// No node with this name.
    UnknownNode(String),
    /// The node is down.
    NodeDown(String),
    /// The chosen coordinator does not replicate the key.
    NotAReplica {
        /// The node asked to coordinate.
        node: String,
        /// The key.
        key: String,
    },
    /// The key is empty.
    EmptyKey,
    /// The context names a write that cannot have happened.
    BadContext(String),
    /// The write would leave more than [`MAX_SIBLINGS`] concurrent versions.
    TooManySiblings(String),
    /// The configuration is impossible (for example R > N).
    InvalidConfig(String),
}

impl fmt::Display for KvError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            KvError::Quorum { op, needed, got } => {
                write!(f, "{op} quorum not met: needed {needed}, got {got}")
            }
            KvError::UnknownNode(n) => write!(f, "unknown node {n:?}"),
            KvError::NodeDown(n) => write!(f, "node {n:?} is down"),
            KvError::NotAReplica { node, key } => {
                write!(f, "node {node:?} is not a replica of key {key:?}")
            }
            KvError::EmptyKey => write!(f, "the key must not be empty"),
            KvError::BadContext(m) => write!(f, "bad context: {m}"),
            KvError::TooManySiblings(key) => write!(
                f,
                "key {key:?} already has {MAX_SIBLINGS} concurrent versions: read it, merge them and write with the context"
            ),
            KvError::InvalidConfig(m) => write!(f, "invalid configuration: {m}"),
        }
    }
}

impl std::error::Error for KvError {}

/// What a write did.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WriteReport {
    /// The node that coordinated the write.
    pub coordinator: String,
    /// The new version's clock (the client's next context). It covers what
    /// this write had seen and nothing else, so using it never replaces a
    /// sibling the client has not read.
    pub clock: VClock,
    /// Acknowledgements (replicas plus hint holders).
    pub acks: usize,
    /// Replicas that stored the version.
    pub written: Vec<String>,
    /// `(holder, intended replica)` for every hinted copy.
    pub hinted: Vec<(String, String)>,
    /// Replicas that got neither the version nor a stand-in.
    pub missed: Vec<String>,
}

/// What a read returned and repaired.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ReadReport {
    /// The reconciled versions from the first R replies; more than one
    /// means concurrent writes (siblings). Tombstones included.
    pub versions: Vec<Versioned>,
    /// Merge of the returned versions' clocks: send it with the next write.
    pub context: VClock,
    /// Replicas whose replies built the answer (the first R).
    pub answered_by: Vec<String>,
    /// Replicas sent missing versions by read repair.
    pub repaired: Vec<String>,
}

impl ReadReport {
    /// The live values (tombstones left out), in sibling order.
    pub fn values(&self) -> Vec<&str> {
        self.versions
            .iter()
            .filter_map(|v| v.value.as_deref())
            .collect()
    }

    /// Whether the key has at least one live value.
    pub fn found(&self) -> bool {
        !self.values().is_empty()
    }

    /// Whether concurrent versions were returned.
    pub fn has_siblings(&self) -> bool {
        self.versions.len() > 1
    }
}

/// One delivered hint.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Delivery {
    /// The node that held the hint.
    pub from: String,
    /// The replica it was meant for.
    pub to: String,
    /// The key.
    pub key: String,
}

/// What one anti-entropy exchange between two replicas found and fixed.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncReport {
    /// First node.
    pub a: String,
    /// Second node.
    pub b: String,
    /// Keys both nodes replicate (what a naive comparison would send).
    pub shared_keys: usize,
    /// Merkle hashes compared.
    pub hashes_compared: usize,
    /// Leaves (key ranges) that differed.
    pub differing_leaves: usize,
    /// Keys inside the differing leaves (compared one by one).
    pub keys_in_differing_leaves: usize,
    /// Keys whose versions were exchanged, in order.
    pub repaired_keys: Vec<String>,
}

/// Where one copy of a write goes.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Target {
    /// The node that receives it.
    pub node: String,
    /// `Some(replica)` when the node keeps it as a hint for that replica.
    pub hint_for: Option<String>,
}

/// A write whose version is built and whose destinations are chosen, but
/// not yet delivered (see [`Cluster::prepare_write`]).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PreparedWrite {
    /// The key.
    pub key: String,
    /// The coordinating replica.
    pub coordinator: String,
    /// The new version.
    pub version: Versioned,
    /// One destination per home replica that has one.
    pub targets: Vec<Target>,
    /// Replicas with neither a believed-up home node nor a stand-in.
    pub missed: Vec<String>,
}

/// What a membership change moved.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RebalanceReport {
    /// The node that joined or left.
    pub node: String,
    /// Key copies streamed to nodes that became replicas.
    pub keys_streamed: usize,
    /// Entries dropped from nodes that stopped being replicas.
    pub keys_dropped: usize,
    /// Keys held per node before the change.
    pub before: BTreeMap<String, usize>,
    /// Keys held per node after the change.
    pub after: BTreeMap<String, usize>,
}

/// A simulated Dynamo-style cluster.
#[derive(Debug, Clone)]
pub struct Cluster {
    cfg: Config,
    ring: Ring,
    nodes: BTreeMap<String, Node>,
    now_ms: u64,
    detector: bool,
    suspected: BTreeSet<String>,
    /// Last generation of every node that was removed.
    retired: BTreeMap<String, u64>,
    /// Nodes that were down during a membership change: they may hold keys
    /// or hints that belong elsewhere now (see [`Cluster::handoff`]).
    unsettled: BTreeSet<String>,
}

/// Names end up in the clocks' text form, in a response header, in URLs and
/// in metric labels, so only characters that are plain in all of them.
fn valid_name(n: &str) -> bool {
    (1..=64).contains(&n.len())
        && n.bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.'))
}

const NAME_RULE: &str = "1 to 64 letters, digits, '-', '_' or '.'";

impl Cluster {
    /// A cluster of `names`, all up. Fails unless 1 <= R, W <= N <= nodes.
    pub fn new(cfg: Config, names: &[&str]) -> Result<Self, KvError> {
        let distinct: BTreeSet<&str> = names.iter().copied().collect();
        if distinct.len() != names.len() || !names.iter().all(|n| valid_name(n)) {
            return Err(KvError::InvalidConfig(format!(
                "node names must be unique and {NAME_RULE}"
            )));
        }
        if cfg.n == 0 || cfg.n > names.len() {
            return Err(KvError::InvalidConfig(format!(
                "N = {} needs 1..={} nodes",
                cfg.n,
                names.len()
            )));
        }
        if !(1..=cfg.n).contains(&cfg.r) || !(1..=cfg.n).contains(&cfg.w) {
            return Err(KvError::InvalidConfig(format!(
                "R = {} and W = {} must be in 1..={}",
                cfg.r, cfg.w, cfg.n
            )));
        }
        let ring = Ring::with_nodes(cfg.vnodes, names);
        let nodes = names
            .iter()
            .map(|n| (n.to_string(), Node::with_storage(n, cfg.storage.clone())))
            .collect();
        Ok(Cluster {
            cfg,
            ring,
            nodes,
            now_ms: 0,
            detector: false,
            suspected: BTreeSet::new(),
            retired: BTreeMap::new(),
            unsettled: BTreeSet::new(),
        })
    }

    /// The settings.
    pub fn config(&self) -> &Config {
        &self.cfg
    }

    /// Change R and W at run time (tunable consistency per workload).
    pub fn set_quorum(&mut self, r: usize, w: usize) -> Result<(), KvError> {
        if !(1..=self.cfg.n).contains(&r) || !(1..=self.cfg.n).contains(&w) {
            return Err(KvError::InvalidConfig(format!(
                "R = {r} and W = {w} must be in 1..={}",
                self.cfg.n
            )));
        }
        self.cfg.r = r;
        self.cfg.w = w;
        Ok(())
    }

    /// The ring.
    pub fn ring(&self) -> &Ring {
        &self.ring
    }

    /// A node by name.
    pub fn node(&self, name: &str) -> Option<&Node> {
        self.nodes.get(name)
    }

    /// All nodes, by name.
    pub fn nodes(&self) -> impl Iterator<Item = &Node> {
        self.nodes.values()
    }

    fn node_mut(&mut self, name: &str) -> Result<&mut Node, KvError> {
        self.nodes
            .get_mut(name)
            .ok_or_else(|| KvError::UnknownNode(name.to_string()))
    }

    fn is_up(&self, name: &str) -> bool {
        self.nodes.get(name).is_some_and(Node::is_up)
    }

    /// Whether the coordinator believes `name` is up: the truth by default,
    /// the failure detector's verdict after
    /// [`Cluster::use_failure_detector`].
    pub fn believed_up(&self, name: &str) -> bool {
        if self.detector {
            self.nodes.contains_key(name) && !self.suspected.contains(name)
        } else {
            self.is_up(name)
        }
    }

    /// Route by failure-detector suspicion instead of by the truth.
    pub fn use_failure_detector(&mut self, on: bool) {
        self.detector = on;
    }

    /// Record the failure detector's verdict on a node.
    pub fn set_suspected(&mut self, name: &str, suspected: bool) -> Result<(), KvError> {
        if !self.nodes.contains_key(name) {
            return Err(KvError::UnknownNode(name.to_string()));
        }
        if suspected {
            self.suspected.insert(name.to_string());
        } else {
            self.suspected.remove(name);
        }
        Ok(())
    }

    /// Whether the failure detector suspects `name`.
    pub fn is_suspected(&self, name: &str) -> bool {
        self.suspected.contains(name)
    }

    /// Virtual time in ms (used by the storage engines for tombstone
    /// grace periods).
    pub fn now(&self) -> u64 {
        self.now_ms
    }

    /// Move virtual time forward (it stops at `u64::MAX`).
    pub fn advance(&mut self, ms: u64) {
        self.now_ms = self.now_ms.saturating_add(ms);
        let now = self.now_ms;
        for n in self.nodes.values_mut() {
            n.engine_mut().set_now(now);
        }
    }

    /// Crash a node (it keeps its data).
    pub fn fail(&mut self, name: &str) -> Result<(), KvError> {
        self.node_mut(name)?.set_up(false);
        Ok(())
    }

    /// Bring a node back. Hints for it are delivered by [`Cluster::handoff`].
    pub fn recover(&mut self, name: &str) -> Result<(), KvError> {
        self.node_mut(name)?.set_up(true);
        Ok(())
    }

    /// Kill a node's process: it goes down and loses its memtable; its WAL
    /// keeps what was synced plus `keep_unsynced` bytes. [`Cluster::recover`]
    /// replays the WAL.
    pub fn crash(&mut self, name: &str, keep_unsynced: usize) -> Result<(), KvError> {
        self.node_mut(name)?.crash(keep_unsynced);
        Ok(())
    }

    /// Major compaction on one node. Nodes compact on their own schedule, so
    /// one may have purged a tombstone that the others still hold.
    pub fn compact(&mut self, name: &str) -> Result<(), KvError> {
        self.node_mut(name)?.engine_mut().major_compact();
        Ok(())
    }

    /// Major compaction on every node (purges tombstones past their grace
    /// period).
    pub fn compact_all(&mut self) {
        for n in self.nodes.values_mut() {
            n.engine_mut().major_compact();
        }
    }

    /// Erase a node's data and hints (a replaced disk); it stays up.
    pub fn wipe(&mut self, name: &str) -> Result<(), KvError> {
        self.node_mut(name)?.wipe();
        Ok(())
    }

    /// The key's N replicas, in preference order.
    pub fn preference_list(&self, key: &str) -> Vec<String> {
        self.ring.preference_list(key, self.cfg.n)
    }

    /// Write `value` with the first healthy replica as coordinator.
    /// `context` is the clock from the last read (empty for a blind write).
    pub fn put(
        &mut self,
        key: &str,
        value: &str,
        context: &VClock,
    ) -> Result<WriteReport, KvError> {
        let coordinator = self.default_coordinator(key, self.cfg.w)?;
        self.write(&coordinator, key, Some(value), context)
    }

    /// Write through a chosen coordinator (which must be an up replica).
    pub fn put_via(
        &mut self,
        coordinator: &str,
        key: &str,
        value: &str,
        context: &VClock,
    ) -> Result<WriteReport, KvError> {
        self.write(coordinator, key, Some(value), context)
    }

    /// Delete: write a tombstone that supersedes `context`, or, without a
    /// context, every version the coordinator holds.
    pub fn delete(&mut self, key: &str, context: &VClock) -> Result<WriteReport, KvError> {
        let coordinator = self.default_coordinator(key, self.cfg.w)?;
        self.write(&coordinator, key, None, context)
    }

    /// [`Cluster::put`] with this request's own consistency level instead
    /// of W.
    pub fn put_at(
        &mut self,
        key: &str,
        value: &str,
        context: &VClock,
        level: Consistency,
    ) -> Result<WriteReport, KvError> {
        let w = level.replicas(self.cfg.n);
        let coordinator = self.default_coordinator(key, w)?;
        self.write_w(&coordinator, key, Some(value), context, w)
    }

    /// [`Cluster::put_via`] with a consistency level.
    pub fn put_via_at(
        &mut self,
        coordinator: &str,
        key: &str,
        value: &str,
        context: &VClock,
        level: Consistency,
    ) -> Result<WriteReport, KvError> {
        self.write_w(
            coordinator,
            key,
            Some(value),
            context,
            level.replicas(self.cfg.n),
        )
    }

    /// [`Cluster::delete`] with a consistency level.
    pub fn delete_at(
        &mut self,
        key: &str,
        context: &VClock,
        level: Consistency,
    ) -> Result<WriteReport, KvError> {
        let w = level.replicas(self.cfg.n);
        let coordinator = self.default_coordinator(key, w)?;
        self.write_w(&coordinator, key, None, context, w)
    }

    /// [`Cluster::delete`] through a chosen coordinator.
    pub fn delete_via(
        &mut self,
        coordinator: &str,
        key: &str,
        context: &VClock,
    ) -> Result<WriteReport, KvError> {
        self.write(coordinator, key, None, context)
    }

    /// [`Cluster::delete_via`] with a consistency level.
    pub fn delete_via_at(
        &mut self,
        coordinator: &str,
        key: &str,
        context: &VClock,
        level: Consistency,
    ) -> Result<WriteReport, KvError> {
        self.write_w(coordinator, key, None, context, level.replicas(self.cfg.n))
    }

    fn default_coordinator(&self, key: &str, w: usize) -> Result<String, KvError> {
        if key.is_empty() {
            return Err(KvError::EmptyKey);
        }
        self.preference_list(key)
            .into_iter()
            .find(|n| self.believed_up(n) && self.is_up(n))
            .ok_or(KvError::Quorum {
                op: "write",
                needed: w,
                got: 0,
            })
    }

    fn write(
        &mut self,
        coordinator: &str,
        key: &str,
        value: Option<&str>,
        context: &VClock,
    ) -> Result<WriteReport, KvError> {
        self.write_w(coordinator, key, value, context, self.cfg.w)
    }

    fn write_w(
        &mut self,
        coordinator: &str,
        key: &str,
        value: Option<&str>,
        context: &VClock,
        w: usize,
    ) -> Result<WriteReport, KvError> {
        let p = self.prepare_write(coordinator, key, value, context)?;
        let mut report = WriteReport {
            coordinator: p.coordinator.clone(),
            clock: p.version.clock.clone(),
            acks: 0,
            written: Vec::new(),
            hinted: Vec::new(),
            missed: p.missed.clone(),
        };
        for t in &p.targets {
            if self.deliver(key, t, &p.version) {
                report.acks += 1;
                match &t.hint_for {
                    None => report.written.push(t.node.clone()),
                    Some(r) => report.hinted.push((t.node.clone(), r.clone())),
                }
            } else {
                // Sent to a node that is down but not suspected: no ack.
                report
                    .missed
                    .push(t.hint_for.clone().unwrap_or_else(|| t.node.clone()));
            }
        }
        if report.acks < w {
            return Err(KvError::Quorum {
                op: "write",
                needed: w,
                got: report.acks,
            });
        }
        Ok(report)
    }

    /// Steps 1 to 3 of a write without delivering anything: check the
    /// coordinator, build the new version and choose where each copy goes
    /// (a believed-up home replica, or a stand-in further round the ring
    /// that keeps a hint). The load simulation delivers the copies later,
    /// each after its own network delay, with [`Cluster::deliver`].
    /// Deliver the coordinator's own copy before you prepare its next write
    /// of the key: its counter goes on from what it holds.
    pub fn prepare_write(
        &self,
        coordinator: &str,
        key: &str,
        value: Option<&str>,
        context: &VClock,
    ) -> Result<PreparedWrite, KvError> {
        if key.is_empty() {
            return Err(KvError::EmptyKey);
        }
        let walk = self.ring.walk(key);
        let home: Vec<String> = walk.iter().take(self.cfg.n).cloned().collect();
        let coord = self
            .nodes
            .get(coordinator)
            .ok_or_else(|| KvError::UnknownNode(coordinator.to_string()))?;
        if !coord.is_up() {
            return Err(KvError::NodeDown(coordinator.to_string()));
        }
        if !home.iter().any(|h| h == coordinator) {
            return Err(KvError::NotAReplica {
                node: coordinator.to_string(),
                key: key.to_string(),
            });
        }
        self.check_context(coord, key, context)?;
        let held = coord.versions(key);
        // Without a context the client says "I have read nothing". A put
        // then replaces nothing but a finished delete; a delete means "what
        // is there now".
        let mut clock = context.clone();
        if context.is_empty() {
            for v in held.iter().filter(|v| value.is_none() || v.value.is_none()) {
                clock = clock.merge(&v.clock);
            }
        }
        // The dot goes above every counter this coordinator has issued for
        // the key, and only the dot is added, not the counters below it:
        // those are writes this client has not seen (see vclock.rs).
        let me = coord.clock_name();
        let dot = coord
            .highest_issued(key)
            .checked_add(1)
            .ok_or_else(|| KvError::BadContext(format!("{me:?} has no counters left")))?;
        clock.add(&me, dot);
        if held.iter().filter(|v| !clock.descends(&v.clock)).count() >= MAX_SIBLINGS {
            return Err(KvError::TooManySiblings(key.to_string()));
        }
        let version = Versioned {
            value: value.map(str::to_string),
            clock,
        };
        // Stand-ins come from beyond the N replicas, in ring order, each
        // used once, and only if believed up.
        let mut stand_ins = walk
            .iter()
            .skip(self.cfg.n)
            .filter(|n| self.believed_up(n))
            .cloned()
            .collect::<Vec<_>>()
            .into_iter();
        let mut targets = Vec::new();
        let mut missed = Vec::new();
        for replica in &home {
            // The coordinator always keeps its own copy, even if the failure
            // detector suspects it: its next counter depends on it.
            if replica == coordinator || self.believed_up(replica) {
                targets.push(Target {
                    node: replica.clone(),
                    hint_for: None,
                });
            } else if let Some(holder) = self.cfg.hinted_handoff.then(|| stand_ins.next()).flatten()
            {
                targets.push(Target {
                    node: holder,
                    hint_for: Some(replica.clone()),
                });
            } else {
                missed.push(replica.clone());
            }
        }
        Ok(PreparedWrite {
            key: key.to_string(),
            coordinator: coordinator.to_string(),
            version,
            targets,
            missed,
        })
    }

    /// A context is a client's claim about what it has read. Refuse one that
    /// names a node that never existed or a write of the coordinator's that
    /// it never made: such a claim would cover, and so hide, later writes.
    /// About the other nodes' newest writes the coordinator cannot be sure.
    fn check_context(&self, coord: &Node, key: &str, context: &VClock) -> Result<(), KvError> {
        let bad = |m: String| Err(KvError::BadContext(m));
        let me = coord.clock_name();
        for (name, counter) in context.entries() {
            let (node, generation) = match name.split_once('~') {
                None => (name, Some(1)),
                // Only as `clock_name` spells it: not "~1", "~02" or "~+2".
                Some((n, g)) => (
                    n,
                    g.parse()
                        .ok()
                        .filter(|v: &u64| *v > 1 && v.to_string() == g),
                ),
            };
            let newest = self
                .nodes
                .get(node)
                .map(Node::generation)
                .or_else(|| self.retired.get(node).copied());
            if !matches!((generation, newest), (Some(g), Some(max)) if (1..=max).contains(&g)) {
                return bad(format!("no node ever wrote as {name:?}"));
            }
            let issued = coord.highest_issued(key);
            if name == me && counter > issued {
                return bad(format!(
                    "{name}:{counter} names a write {name} has not made, its last is {issued}"
                ));
            }
            if counter > MAX_CONTEXT_COUNTER && counter > coord.counter_for(key, name) {
                return bad(format!("counter {counter} is too large"));
            }
        }
        Ok(())
    }

    /// Deliver one copy of a write. Returns whether it was acknowledged
    /// (the receiving node is really up); a copy sent to a down node is
    /// lost.
    pub fn deliver(&mut self, key: &str, target: &Target, version: &Versioned) -> bool {
        let Some(node) = self.nodes.get_mut(&target.node) else {
            return false;
        };
        if !node.is_up() {
            return false;
        }
        match &target.hint_for {
            None => {
                node.store(key, version.clone());
            }
            Some(replica) => node.add_hint(Hint {
                for_node: replica.clone(),
                key: key.to_string(),
                version: version.clone(),
            }),
        }
        true
    }

    /// Read `key`: see the module docs. A key never written reads as an
    /// empty version list, not an error.
    pub fn get(&mut self, key: &str) -> Result<ReadReport, KvError> {
        self.read_r(key, self.cfg.r)
    }

    /// [`Cluster::get`] with this request's own consistency level instead
    /// of R.
    pub fn get_at(&mut self, key: &str, level: Consistency) -> Result<ReadReport, KvError> {
        self.read_r(key, level.replicas(self.cfg.n))
    }

    fn read_r(&mut self, key: &str, r: usize) -> Result<ReadReport, KvError> {
        if key.is_empty() {
            return Err(KvError::EmptyKey);
        }
        let replies = self.replies(key);
        if replies.len() < r {
            return Err(KvError::Quorum {
                op: "read",
                needed: r,
                got: replies.len(),
            });
        }
        let answer = &replies[..r];
        let versions = reconcile(answer.iter().flat_map(|(_, vs)| vs.iter().cloned()));
        let context = versions
            .iter()
            .fold(VClock::new(), |acc, v| acc.merge(&v.clock));
        let answered_by = answer.iter().map(|(n, _)| n.clone()).collect();
        let repaired = if self.cfg.read_repair {
            self.repair(key, &replies)
        } else {
            Vec::new()
        };
        Ok(ReadReport {
            versions,
            context,
            answered_by,
            repaired,
        })
    }

    /// What every replica of `key` that answers would say, in
    /// preference-list order: those believed up that really are up.
    pub fn replies(&self, key: &str) -> Vec<(String, Vec<Versioned>)> {
        self.preference_list(key)
            .into_iter()
            .filter(|n| self.believed_up(n) && self.is_up(n))
            .map(|n| {
                let vs = self.nodes[&n].versions(key);
                (n, vs)
            })
            .collect()
    }

    /// Read repair: send every replica in `replies` the versions it lacks
    /// from the reconciled set of all of them. Returns the replicas fixed.
    pub fn repair(&mut self, key: &str, replies: &[(String, Vec<Versioned>)]) -> Vec<String> {
        // Repair against everything every replica said, not only the
        // first R: late replies can carry the newest version.
        let full = reconcile(replies.iter().flat_map(|(_, vs)| vs.iter().cloned()));
        let mut repaired = Vec::new();
        for (n, held) in replies {
            if *held != full {
                if let Some(node) = self.nodes.get_mut(n) {
                    for v in &full {
                        node.store(key, v.clone());
                    }
                    repaired.push(n.clone());
                }
            }
        }
        repaired
    }

    /// Deliver every hint whose intended replica is up again. A node that
    /// was down during a membership change first passes on what it holds for
    /// ranges it no longer replicates. Returns the deliveries in order
    /// (holders by name, hints in arrival order).
    pub fn handoff(&mut self) -> Vec<Delivery> {
        let mut out = self.settle();
        let up: BTreeSet<String> = self
            .nodes
            .values()
            .filter(|n| n.is_up() && self.believed_up(n.name()))
            .map(|n| n.name().to_string())
            .collect();
        let holders: Vec<String> = self
            .nodes
            .values()
            .filter(|n| n.is_up())
            .map(|n| n.name().to_string())
            .collect();
        for holder in holders {
            let hints = self
                .nodes
                .get_mut(&holder)
                .expect("holder exists")
                .take_hints(|to| up.contains(to));
            for h in hints {
                // Delivery goes through the normal storage rule, so a hint
                // older than what the replica has since received is ignored.
                self.nodes
                    .get_mut(&h.for_node)
                    .expect("target exists")
                    .store(&h.key, h.version);
                out.push(Delivery {
                    from: holder.clone(),
                    to: h.for_node,
                    key: h.key,
                });
            }
        }
        out
    }

    /// Compare nodes `a` and `b` with Merkle trees over the keys they both
    /// replicate, and exchange versions for the keys in differing ranges.
    pub fn anti_entropy(&mut self, a: &str, b: &str) -> Result<SyncReport, KvError> {
        for n in [a, b] {
            if !self.nodes.contains_key(n) {
                return Err(KvError::UnknownNode(n.to_string()));
            }
            if !self.is_up(n) {
                return Err(KvError::NodeDown(n.to_string()));
            }
        }
        let depth = self.cfg.merkle_depth;
        let candidates: BTreeSet<String> = self.nodes[a]
            .keys()
            .into_iter()
            .chain(self.nodes[b].keys())
            .collect();
        let shared: Vec<String> = candidates
            .into_iter()
            .filter(|k| {
                let p = self.preference_list(k);
                p.iter().any(|n| n == a) && p.iter().any(|n| n == b)
            })
            .collect();
        let tree = |node: &Node| {
            let entries: Vec<(String, u64)> = shared
                .iter()
                .filter_map(|k| {
                    let vs = node.versions(k);
                    (!vs.is_empty()).then(|| (k.clone(), digest(k, &vs)))
                })
                .collect();
            MerkleTree::build(depth, &entries)
        };
        let diff = tree(&self.nodes[a]).diff(&tree(&self.nodes[b]));
        let leaves: BTreeSet<usize> = diff.leaves.iter().copied().collect();
        let mut report = SyncReport {
            a: a.to_string(),
            b: b.to_string(),
            shared_keys: shared.len(),
            hashes_compared: diff.hashes_compared,
            differing_leaves: leaves.len(),
            keys_in_differing_leaves: 0,
            repaired_keys: Vec::new(),
        };
        for k in shared
            .iter()
            .filter(|k| leaves.contains(&MerkleTree::leaf_of(k, depth)))
        {
            report.keys_in_differing_leaves += 1;
            let (va, vb) = (self.nodes[a].versions(k), self.nodes[b].versions(k));
            if va == vb {
                continue;
            }
            let mut changed = false;
            for v in vb.iter().cloned() {
                changed |= matches!(self.node_mut(a)?.store(k, v), StoreOutcome::Stored { .. });
            }
            for v in va.iter().cloned() {
                changed |= matches!(self.node_mut(b)?.store(k, v), StoreOutcome::Stored { .. });
            }
            if changed {
                report.repaired_keys.push(k.clone());
            }
        }
        Ok(report)
    }

    /// Run [`Cluster::anti_entropy`] for every pair of up nodes (in name
    /// order) that share keys, as a periodic sweep would.
    pub fn anti_entropy_all(&mut self) -> Vec<SyncReport> {
        let up: Vec<String> = self
            .nodes
            .values()
            .filter(|n| n.is_up())
            .map(|n| n.name().to_string())
            .collect();
        let mut out = Vec::new();
        for i in 0..up.len() {
            for j in i + 1..up.len() {
                if let Ok(r) = self.anti_entropy(&up[i], &up[j]) {
                    if r.shared_keys > 0 {
                        out.push(r);
                    }
                }
            }
        }
        out
    }

    fn key_counts(&self) -> BTreeMap<String, usize> {
        self.nodes
            .iter()
            .map(|(n, node)| (n.clone(), node.len()))
            .collect()
    }

    fn all_keys(&self) -> BTreeSet<String> {
        self.nodes.values().flat_map(Node::keys).collect()
    }

    /// Every key with its preference list (taken before a membership change).
    fn placement(&self) -> BTreeMap<String, Vec<String>> {
        self.all_keys()
            .into_iter()
            .map(|k| {
                let p = self.preference_list(&k);
                (k, p)
            })
            .collect()
    }

    /// Store `versions` on `node`, or, while it is down, leave them as hints
    /// with an up node, if possible one that has no copy of them yet (two
    /// copies on one machine are lost together). Never write to a node that
    /// is down: a crashed one still has unreplayed records in its log, and a
    /// flush would drop them.
    fn place(&mut self, node: &str, key: &str, versions: &[Versioned]) {
        if let Some(n) = self.nodes.get_mut(node).filter(|n| n.is_up()) {
            for v in versions {
                n.store(key, v.clone());
            }
            return;
        }
        for v in versions {
            self.keep_hint(Hint {
                for_node: node.to_string(),
                key: key.to_string(),
                version: v.clone(),
            });
        }
    }

    fn keep_hint(&mut self, hint: Hint) {
        let mut up: Vec<&mut Node> = self.nodes.values_mut().filter(|n| n.is_up()).collect();
        let at = up
            .iter()
            .position(|n| {
                let same = |v: &Versioned| v.clock.descends(&hint.version.clock);
                !n.versions(&hint.key).iter().any(same)
                    && !n
                        .hints()
                        .iter()
                        .any(|h| h.key == hint.key && same(&h.version))
            })
            .unwrap_or(0);
        // The callers have made sure that at least one node is up.
        if let Some(holder) = up.get_mut(at) {
            holder.add_hint(hint);
        }
    }

    /// Copy each key to the nodes that are in its new preference list but
    /// were not in its old one, from the old replicas that are up. `leaving`
    /// is one of them when a node is being removed. Returns the copies made.
    fn stream(&mut self, old: &BTreeMap<String, Vec<String>>, leaving: Option<&Node>) -> usize {
        let mut streamed = 0;
        for (key, before) in old {
            let after = self.preference_list(key);
            let gaining: Vec<&String> = after.iter().filter(|n| !before.contains(n)).collect();
            if gaining.is_empty() {
                continue;
            }
            let versions = reconcile(
                before
                    .iter()
                    .filter_map(|n| {
                        self.nodes
                            .get(n)
                            .or_else(|| leaving.filter(|l| l.name() == n))
                    })
                    .filter(|n| n.is_up())
                    .flat_map(|n| n.versions(key)),
            );
            if versions.is_empty() {
                continue;
            }
            for n in gaining {
                self.place(n, key, &versions);
                streamed += 1;
                // It may already keep the same write as a hint for another
                // replica. One machine must not hold both copies.
                let node = self.nodes.get_mut(n).expect("a member");
                for h in node.take_hints_where(|h| h.key == *key) {
                    self.keep_hint(h);
                }
            }
        }
        streamed
    }

    /// After a membership change: hints for a node that no longer replicates
    /// the key go to the key's replicas of today, and nodes that are down
    /// are marked, so that [`Cluster::handoff`] settles them later.
    fn after_membership_change(&mut self) {
        let (up, down): (Vec<String>, Vec<String>) = self
            .nodes
            .keys()
            .cloned()
            .partition(|n| self.nodes[n].is_up());
        self.unsettled.extend(down);
        for n in up {
            self.rehome_hints(&n);
        }
    }

    fn rehome_hints(&mut self, holder: &str) -> Vec<Delivery> {
        let (ring, n) = (&self.ring, self.cfg.n);
        let node = self.nodes.get_mut(holder).expect("a member");
        let stale =
            node.take_hints_where(|h| !ring.preference_list(&h.key, n).contains(&h.for_node));
        let mut out = Vec::new();
        for h in stale {
            for to in self.preference_list(&h.key) {
                self.place(&to, &h.key, std::slice::from_ref(&h.version));
                out.push(Delivery {
                    from: holder.to_string(),
                    to,
                    key: h.key.clone(),
                });
            }
        }
        out
    }

    /// Nodes that were down during a membership change and are back: pass on
    /// their hints and the keys they no longer replicate, then drop those
    /// keys. Such a node may hold the only copy of an acknowledged write.
    fn settle(&mut self) -> Vec<Delivery> {
        let back: Vec<String> = self
            .unsettled
            .iter()
            .filter(|n| self.is_up(n))
            .cloned()
            .collect();
        let mut out = Vec::new();
        for name in back {
            self.unsettled.remove(&name);
            out.extend(self.rehome_hints(&name));
            let mut moved = BTreeSet::new();
            for key in self.nodes[&name].keys() {
                let home = self.preference_list(&key);
                if home.contains(&name) {
                    continue;
                }
                let versions = self.nodes[&name].versions(&key);
                for to in home {
                    self.place(&to, &key, &versions);
                    out.push(Delivery {
                        from: name.clone(),
                        to,
                        key: key.clone(),
                    });
                }
                moved.insert(key);
            }
            if !moved.is_empty() {
                self.node_mut(&name)
                    .expect("a member")
                    .retain_keys(|k| !moved.contains(k));
            }
        }
        out
    }

    /// A new node joins: it takes over a share of the ring (about 1/nodes
    /// of the keys, from every other node), each key it now replicates is
    /// streamed to it from the old replicas, and nodes that are no longer
    /// replicas of a key drop it (cleanup). A node that is down keeps what
    /// it has until it is back: it could not be a source, so it may hold a
    /// write that nobody streamed.
    pub fn add_node(&mut self, name: &str) -> Result<RebalanceReport, KvError> {
        if !valid_name(name) || self.nodes.contains_key(name) {
            return Err(KvError::InvalidConfig(format!(
                "cannot add node {name:?}: names must be new and {NAME_RULE}"
            )));
        }
        let before = self.key_counts();
        let old = self.placement();
        // A name that is used again must not repeat its old counters.
        let generation = self.retired.remove(name).map_or(1, |g| g + 1);
        let mut node = Node::with_generation(name, self.cfg.storage.clone(), generation);
        node.engine_mut().set_now(self.now_ms);
        self.nodes.insert(name.to_string(), node);
        self.ring.add(name);
        let keys_streamed = self.stream(&old, None);
        let mut keys_dropped = 0;
        let names: Vec<String> = self.nodes.keys().cloned().collect();
        for n in names
            .into_iter()
            .filter(|n| self.is_up(n))
            .collect::<Vec<_>>()
        {
            let leaving: BTreeSet<&String> = old
                .iter()
                .filter(|(k, before)| {
                    before.contains(&n) && !self.ring.preference_list(k, self.cfg.n).contains(&n)
                })
                .map(|(k, _)| k)
                .collect();
            if !leaving.is_empty() {
                keys_dropped += self
                    .nodes
                    .get_mut(&n)
                    .expect("listed")
                    .retain_keys(|k| !leaving.contains(&k.to_string()));
            }
        }
        self.after_membership_change();
        Ok(RebalanceReport {
            node: name.to_string(),
            keys_streamed,
            keys_dropped,
            before,
            after: self.key_counts(),
        })
    }

    /// A node is decommissioned: its ranges pass to the next nodes round
    /// the ring, each key is streamed to its new replicas (the leaving node
    /// is one of the sources), and the hints it held, or that others held
    /// for it, are handed on so no acknowledged write is lost.
    ///
    /// The node must be up, because it may hold the only copy of a write.
    /// If its machine is gone for good, say so first: `wipe` it, `recover`
    /// it empty, then remove it. At least W other nodes must be up to take
    /// over what it holds.
    pub fn remove_node(&mut self, name: &str) -> Result<RebalanceReport, KvError> {
        let leaving = self
            .nodes
            .get(name)
            .ok_or_else(|| KvError::UnknownNode(name.to_string()))?;
        if self.nodes.len() <= self.cfg.n {
            return Err(KvError::InvalidConfig(format!(
                "removing {name:?} would leave fewer than N = {} nodes",
                self.cfg.n
            )));
        }
        if !leaving.is_up() {
            return Err(KvError::NodeDown(name.to_string()));
        }
        // An acknowledged write has W copies. With fewer than W other nodes
        // up there is nowhere to keep as many.
        let others = self.nodes.values().filter(|n| n.is_up()).count() - 1;
        if others < self.cfg.w {
            return Err(KvError::Quorum {
                op: "write",
                needed: self.cfg.w,
                got: others,
            });
        }
        // Whatever can be delivered is delivered first, so that the copies
        // that stay behind are on as many nodes as possible.
        self.handoff();
        let before = self.key_counts();
        let old = self.placement();
        let mut gone = self.nodes.remove(name).expect("checked");
        self.ring.remove(name);
        self.suspected.remove(name);
        self.retired.insert(name.to_string(), gone.generation());
        let keys_streamed = self.stream(&old, Some(&gone));
        // The hints it held go to their targets, or to all replicas of today
        // if the target is not one of them any more.
        for h in gone.take_hints(|_| true) {
            let mut to = self.preference_list(&h.key);
            if to.contains(&h.for_node) {
                to = vec![h.for_node];
            }
            for n in to {
                self.place(&n, &h.key, std::slice::from_ref(&h.version));
            }
        }
        self.after_membership_change();
        let mut after = self.key_counts();
        after.insert(name.to_string(), 0);
        Ok(RebalanceReport {
            node: name.to_string(),
            keys_streamed,
            keys_dropped: before.get(name).copied().unwrap_or(0),
            before,
            after,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const NODES: [&str; 5] = ["a", "b", "c", "d", "e"];

    fn cluster(cfg: Config) -> Cluster {
        Cluster::new(cfg, &NODES).unwrap()
    }

    fn vc(e: &[(&str, u64)]) -> VClock {
        VClock::from_entries(e)
    }

    #[test]
    fn invalid_configurations_are_refused() {
        let bad = [
            Config {
                n: 0,
                ..Config::default()
            },
            Config {
                n: 6,
                ..Config::default()
            },
            Config {
                r: 4,
                ..Config::default()
            },
            Config {
                w: 0,
                ..Config::default()
            },
        ];
        for cfg in bad {
            assert!(matches!(
                Cluster::new(cfg, &NODES),
                Err(KvError::InvalidConfig(_))
            ));
        }
        assert!(Cluster::new(Config::default(), &["a", "a", "b"]).is_err());
        assert!(Cluster::new(Config::default(), &["a", "b:1", "c"]).is_err());
        let mut c = cluster(Config::default());
        assert!(c.set_quorum(0, 2).is_err());
        assert!(c.set_quorum(3, 1).is_ok());
        assert_eq!((c.config().r, c.config().w), (3, 1));
    }

    #[test]
    fn write_goes_to_the_preference_list_and_reads_back() {
        let mut c = cluster(Config::default());
        let w = c.put("user:1", "Ada", &VClock::new()).unwrap();
        let prefs = c.preference_list("user:1");
        assert_eq!(w.written, prefs);
        assert_eq!(w.coordinator, prefs[0]);
        assert_eq!(w.clock, vc(&[(&prefs[0], 1)]));
        assert_eq!((w.acks, w.hinted.len(), w.missed.len()), (3, 0, 0));
        for n in c.nodes() {
            assert_eq!(
                n.versions("user:1").len(),
                usize::from(prefs.contains(&n.name().to_string()))
            );
        }
        let r = c.get("user:1").unwrap();
        assert_eq!(r.values(), vec!["Ada"]);
        assert_eq!(r.context, w.clock);
        assert_eq!(r.answered_by, prefs[..2].to_vec());
        assert!(r.repaired.is_empty() && !r.has_siblings() && r.found());
        let missing = c.get("never-written").unwrap();
        assert!(missing.versions.is_empty() && !missing.found() && missing.context.is_empty());
    }

    #[test]
    fn update_with_context_replaces_the_old_version() {
        let mut c = cluster(Config::default());
        let w1 = c.put("k", "v1", &VClock::new()).unwrap();
        let w2 = c.put("k", "v2", &w1.clock).unwrap();
        assert_eq!(w2.clock.compare(&w1.clock), crate::vclock::Causality::After);
        assert_eq!(c.get("k").unwrap().values(), vec!["v2"]);
    }

    #[test]
    fn concurrent_writes_become_siblings_and_a_merging_write_resolves_them() {
        let mut c = cluster(Config::default());
        let base = c.put("cart", "milk", &VClock::new()).unwrap().clock;
        let p = c.preference_list("cart");
        let x = c.put_via(&p[0], "cart", "milk,eggs", &base).unwrap();
        let y = c.put_via(&p[1], "cart", "milk,bread", &base).unwrap();
        assert_eq!(
            x.clock.compare(&y.clock),
            crate::vclock::Causality::Concurrent
        );
        let r = c.get("cart").unwrap();
        assert!(r.has_siblings());
        assert_eq!(r.values(), vec!["milk,bread", "milk,eggs"]);
        assert_eq!(r.context, x.clock.merge(&y.clock));
        c.put("cart", "milk,eggs,bread", &r.context).unwrap();
        assert_eq!(c.get("cart").unwrap().values(), vec!["milk,eggs,bread"]);
    }

    #[test]
    fn blind_write_is_never_dropped_as_stale() {
        let mut c = cluster(Config::default());
        let p = c.preference_list("k");
        let w1 = c.put("k", "v1", &VClock::new()).unwrap();
        c.put("k", "v2", &w1.clock).unwrap();
        // Same coordinator: the counter continues above 2, so the blind
        // write is stored, and as it has read nothing it replaces nothing.
        let blind = c.put("k", "v3", &VClock::new()).unwrap();
        assert_eq!(blind.clock.to_string(), format!("{}:0+3", p[0]));
        assert_eq!(c.get("k").unwrap().values(), vec!["v2", "v3"]);
        // Another coordinator: the same.
        c.put_via(&p[1], "k", "v4", &VClock::new()).unwrap();
        assert_eq!(c.get("k").unwrap().values(), vec!["v2", "v3", "v4"]);
        // The read context covers all three; a delete without one means
        // "what is there now", and a write after that starts afresh.
        c.delete("k", &VClock::new()).unwrap();
        assert_eq!(c.get("k").unwrap().versions.len(), 1);
        c.put("k", "v5", &VClock::new()).unwrap();
        assert_eq!(c.get("k").unwrap().values(), vec!["v5"]);
        assert_eq!(c.get("k").unwrap().versions.len(), 1);
    }

    #[test]
    fn down_replica_gets_a_hint_on_the_next_node_and_handoff_delivers_it() {
        let mut c = cluster(Config::default());
        let walk = c.ring().walk("k");
        c.fail(&walk[1]).unwrap();
        let w = c.put("k", "v", &VClock::new()).unwrap();
        assert_eq!(w.acks, 3);
        assert_eq!(w.written, vec![walk[0].clone(), walk[2].clone()]);
        assert_eq!(w.hinted, vec![(walk[3].clone(), walk[1].clone())]);
        assert_eq!(c.node(&walk[3]).unwrap().hints().len(), 1);
        assert!(
            c.node(&walk[3]).unwrap().versions("k").is_empty(),
            "hints are not data"
        );
        assert!(c.handoff().is_empty(), "target still down");
        c.recover(&walk[1]).unwrap();
        let d = c.handoff();
        assert_eq!(
            d,
            vec![Delivery {
                from: walk[3].clone(),
                to: walk[1].clone(),
                key: "k".into()
            }]
        );
        assert_eq!(
            c.node(&walk[1]).unwrap().versions("k")[0].value.as_deref(),
            Some("v")
        );
        assert!(c.node(&walk[3]).unwrap().hints().is_empty());
        assert!(c.handoff().is_empty(), "delivered once");
    }

    #[test]
    fn without_hinted_handoff_a_write_can_miss_its_quorum_but_is_not_rolled_back() {
        let mut c = cluster(Config {
            hinted_handoff: false,
            ..Config::default()
        });
        let p = c.preference_list("k");
        c.fail(&p[1]).unwrap();
        c.fail(&p[2]).unwrap();
        assert_eq!(
            c.put("k", "v", &VClock::new()),
            Err(KvError::Quorum {
                op: "write",
                needed: 2,
                got: 1
            })
        );
        assert_eq!(
            c.node(&p[0]).unwrap().versions("k").len(),
            1,
            "the one replica keeps it"
        );
        assert_eq!(
            c.get("k"),
            Err(KvError::Quorum {
                op: "read",
                needed: 2,
                got: 1
            })
        );
        c.set_quorum(1, 1).unwrap();
        assert_eq!(c.get("k").unwrap().values(), vec!["v"]);
    }

    #[test]
    fn small_r_can_read_stale_and_read_repair_fixes_it() {
        let mut c = cluster(Config {
            r: 1,
            w: 1,
            hinted_handoff: false,
            ..Config::default()
        });
        let p = c.preference_list("k");
        let w1 = c.put("k", "old", &VClock::new()).unwrap();
        c.fail(&p[0]).unwrap();
        c.put("k", "new", &w1.clock).unwrap();
        c.recover(&p[0]).unwrap();
        let r = c.get("k").unwrap();
        assert_eq!(
            r.values(),
            vec!["old"],
            "R = 1: the first replica alone answers, and it missed the write"
        );
        assert_eq!(r.repaired, vec![p[0].clone()]);
        assert_eq!(c.get("k").unwrap().values(), vec!["new"]);
        // With R = 2 the same situation reads the new value.
        let mut c2 = cluster(Config {
            r: 2,
            w: 1,
            hinted_handoff: false,
            ..Config::default()
        });
        let w1 = c2.put("k", "old", &VClock::new()).unwrap();
        c2.fail(&p[0]).unwrap();
        c2.put("k", "new", &w1.clock).unwrap();
        c2.recover(&p[0]).unwrap();
        assert_eq!(c2.get("k").unwrap().values(), vec!["new"]);
    }

    #[test]
    fn read_repair_can_be_turned_off() {
        let mut c = cluster(Config {
            read_repair: false,
            hinted_handoff: false,
            ..Config::default()
        });
        let p = c.preference_list("k");
        c.fail(&p[2]).unwrap();
        c.put("k", "v", &VClock::new()).unwrap();
        c.recover(&p[2]).unwrap();
        assert!(c.get("k").unwrap().repaired.is_empty());
        assert!(c.node(&p[2]).unwrap().versions("k").is_empty());
    }

    #[test]
    fn delete_writes_a_tombstone_that_reads_as_not_found() {
        let mut c = cluster(Config::default());
        let w = c.put("k", "v", &VClock::new()).unwrap();
        c.delete("k", &w.clock).unwrap();
        let r = c.get("k").unwrap();
        assert!(!r.found());
        assert_eq!(r.versions.len(), 1);
        assert!(r.versions[0].value.is_none());
    }

    #[test]
    fn anti_entropy_repairs_a_replica_that_missed_writes() {
        let mut c = cluster(Config {
            hinted_handoff: false,
            read_repair: false,
            ..Config::default()
        });
        for i in 0..200 {
            c.put(&format!("k{i}"), "v1", &VClock::new()).unwrap();
        }
        c.fail("c").unwrap();
        let mut changed = Vec::new();
        for i in 0..200 {
            let key = format!("k{i}");
            if i % 20 == 0 {
                let ctx = c.get(&key).unwrap().context;
                c.put(&key, "v2", &ctx).unwrap();
                if c.preference_list(&key).contains(&"c".to_string()) {
                    changed.push(key);
                }
            }
        }
        c.recover("c").unwrap();
        let reports = c.anti_entropy_all();
        let mut repaired: Vec<String> = reports
            .iter()
            .flat_map(|r| r.repaired_keys.clone())
            .collect();
        repaired.sort();
        repaired.dedup();
        changed.sort();
        assert_eq!(repaired, changed);
        for r in &reports {
            assert!(r.keys_in_differing_leaves <= r.shared_keys);
        }
        // A second sweep finds nothing: every pair compares one root hash.
        assert!(c
            .anti_entropy_all()
            .iter()
            .all(|r| r.hashes_compared == 1 && r.repaired_keys.is_empty()));
    }

    #[test]
    fn anti_entropy_rebuilds_a_wiped_node() {
        let mut c = cluster(Config::default());
        for i in 0..100 {
            c.put(&format!("k{i}"), "v", &VClock::new()).unwrap();
        }
        let before = c.node("b").unwrap().len();
        c.wipe("b").unwrap();
        assert!(c.node("b").unwrap().is_empty());
        c.anti_entropy_all();
        assert_eq!(c.node("b").unwrap().len(), before);
    }

    #[test]
    fn coordinator_and_node_errors() {
        let mut c = cluster(Config::default());
        let p = c.preference_list("k");
        let outsider = NODES.iter().find(|n| !p.contains(&n.to_string())).unwrap();
        assert_eq!(
            c.put_via(outsider, "k", "v", &VClock::new()),
            Err(KvError::NotAReplica {
                node: outsider.to_string(),
                key: "k".into()
            })
        );
        assert_eq!(
            c.put_via("zz", "k", "v", &VClock::new()),
            Err(KvError::UnknownNode("zz".into()))
        );
        c.fail(&p[0]).unwrap();
        assert_eq!(
            c.put_via(&p[0], "k", "v", &VClock::new()),
            Err(KvError::NodeDown(p[0].clone()))
        );
        assert_eq!(
            c.put("k", "v", &VClock::new()).unwrap().coordinator,
            p[1],
            "next healthy replica coordinates"
        );
        assert_eq!(c.put("", "v", &VClock::new()), Err(KvError::EmptyKey));
        assert_eq!(c.get(""), Err(KvError::EmptyKey));
        assert_eq!(c.fail("zz"), Err(KvError::UnknownNode("zz".into())));
        assert!(c.anti_entropy("a", "zz").is_err());
        assert_eq!(
            c.anti_entropy(&p[0], &p[1]),
            Err(KvError::NodeDown(p[0].clone()))
        );
        for p_i in &p {
            c.fail(p_i).unwrap();
        }
        assert_eq!(
            c.put("k", "v", &VClock::new()),
            Err(KvError::Quorum {
                op: "write",
                needed: 2,
                got: 0
            })
        );
        assert!(KvError::Quorum {
            op: "read",
            needed: 2,
            got: 1
        }
        .to_string()
        .contains("needed 2, got 1"));
    }
}
