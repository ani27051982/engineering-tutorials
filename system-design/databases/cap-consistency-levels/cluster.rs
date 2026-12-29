//! The replicated key-value store: nodes, coordinators and per-request
//! consistency levels, on a virtual clock over the simulated [`Network`].
//!
//! A client sends each request to a coordinator in its own region. The
//! coordinator finds the key's replicas on the [`Ring`], sends the request
//! to all of them and answers as soon as the request's consistency level is
//! met ([`Cl::satisfied`]):
//!
//! | level | waits for | with `rf = [3, 2]` (N = 5) |
//! |---|---|---|
//! | `ONE` | any 1 replica | 1 |
//! | `QUORUM` | `N/2 + 1` replicas anywhere | 3 |
//! | `ALL` | every replica | 5 |
//! | `LOCAL_QUORUM` | `rf_local/2 + 1` replicas in the coordinator's region | 2 in us-east, 2 in eu-west |
//!
//! Reads and writes overlap in at least one replica when `R + W > N`
//! (QUORUM + QUORUM: 3 + 3 > 5), which is what makes a read see the last
//! acknowledged write; [`crate::quorum`] checks that by enumeration.
//!
//! What happens around a request:
//!
//! * **Fail fast**: if the coordinator's failure detector says too few
//!   replicas are up to meet the level, it answers `Unavailable` without
//!   sending anything. Otherwise it waits up to `timeout_ms`; a write that
//!   times out *may have been applied* on some replicas (`Timeout` is an
//!   unknown outcome, never a failure, which the history checker respects).
//! * **Read repair**: the coordinator merges the answers ([`reconcile`]).
//!   With [`ReadRepair::Blocking`] it first writes the merged value back to
//!   the answering replicas that were behind and only then replies, which is
//!   what makes QUORUM reads monotonic and linearizable (the write-back
//!   phase of the ABD algorithm). Answers that arrive after the reply are
//!   repaired in the background.
//! * **Hinted handoff**: the coordinator keeps a hint for every replica that
//!   did not acknowledge a write (or was believed down) and replays it when
//!   the replica is back, but only for replicas down less than
//!   `max_hint_window_ms` (Cassandra's `max_hint_window`).
//! * **Sloppy quorum** (`sloppy = true`, Dynamo): replicas believed down are
//!   replaced by the next healthy nodes on the ring, which keep the write
//!   "for" the home replica and hand it off later. Writes stay available,
//!   but `R + W > N` no longer guarantees overlap (example 5).
//! * **Anti-entropy**: every `anti_entropy_ms` each node compares Merkle
//!   trees ([`MerkleTree`]) with the next peer and exchanges the keys that
//!   differ.
//!
//! Everything is deterministic: one event queue ordered by
//! `(time, sequence)`, one seeded random generator, no wall clock.
//!
//! Author: Animesh Kumar Dubey

use crate::crdt::{GCounter, OrSet};
use crate::merkle::{leaf_of, MerkleTree};
use crate::net::{NetConfig, Network};
use crate::ring::Ring;
use crate::rng::SplitMix64;
use crate::version::{
    digest, merge_into, newest, reconcile, Deps, NodeId, Resolution, Ts, VClock, Val, Version,
};
use std::cmp::Ordering;
use std::collections::{BTreeMap, BTreeSet, BinaryHeap, HashMap, VecDeque};
use std::sync::Arc;

/// Siblings a coordinator lets a key collect before it refuses writes that
/// do not merge them (see [`ClusterConfig::max_siblings`]).
pub const MAX_SIBLINGS: usize = 8;

/// A per-request consistency level.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum Cl {
    /// One replica, anywhere.
    One,
    /// A majority of all replicas.
    Quorum,
    /// Every replica.
    All,
    /// A majority of the replicas in the coordinator's region.
    LocalQuorum,
}

impl Cl {
    /// Every level, in the order the reports use.
    pub const EVERY: [Cl; 4] = [Cl::One, Cl::LocalQuorum, Cl::Quorum, Cl::All];

    /// `one`, `quorum`, `all` or `local_quorum` (case-insensitive).
    pub fn parse(s: &str) -> Option<Cl> {
        match s.to_ascii_lowercase().as_str() {
            "one" => Some(Cl::One),
            "quorum" => Some(Cl::Quorum),
            "all" => Some(Cl::All),
            "local_quorum" => Some(Cl::LocalQuorum),
            _ => None,
        }
    }

    /// The name used in URLs and metrics.
    pub fn as_str(&self) -> &'static str {
        match self {
            Cl::One => "one",
            Cl::Quorum => "quorum",
            Cl::All => "all",
            Cl::LocalQuorum => "local_quorum",
        }
    }

    /// How many answers the level needs from region `region`'s point of
    /// view: `(total, local)` (only one of them is non-zero).
    pub fn block_for(&self, rf: &[usize], region: usize) -> (usize, usize) {
        let n: usize = rf.iter().sum();
        match self {
            Cl::One => (1, 0),
            Cl::Quorum => (n / 2 + 1, 0),
            Cl::All => (n, 0),
            Cl::LocalQuorum => (0, rf[region] / 2 + 1),
        }
    }

    /// Do these responders meet the level for a coordinator in `region`?
    pub fn satisfied(
        &self,
        responders: &[NodeId],
        region_of: impl Fn(NodeId) -> usize,
        rf: &[usize],
        region: usize,
    ) -> bool {
        let (total, local) = self.block_for(rf, region);
        if local > 0 {
            responders
                .iter()
                .filter(|&&n| region_of(n) == region)
                .count()
                >= local
        } else {
            responders.len() >= total
        }
    }
}

/// What the coordinator does with replicas whose answer to a read was stale.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ReadRepair {
    /// Nothing.
    Off,
    /// Repair them after replying.
    Async,
    /// Repair the ones the reply depends on before replying (and the rest after).
    Blocking,
}

/// Cluster settings.
#[derive(Debug, Clone)]
pub struct ClusterConfig {
    /// Region names.
    pub regions: Vec<String>,
    /// Nodes in each region.
    pub nodes_per_region: Vec<usize>,
    /// Copies of each key in each region.
    pub rf: Vec<usize>,
    /// Virtual nodes per node on the ring.
    pub vnodes: usize,
    /// Last writer wins or vector clocks.
    pub resolution: Resolution,
    /// With vector clocks: a coordinator whose own copy of the key would
    /// hold more siblings than this refuses the write
    /// ([`Outcome::Conflict`]) until somebody merges them.
    pub max_siblings: usize,
    /// Coordinator timeout.
    pub timeout_ms: u64,
    /// Read repair mode.
    pub read_repair: ReadRepair,
    /// Store and replay hints.
    pub hints: bool,
    /// Stop hinting for a replica believed down longer than this.
    pub max_hint_window_ms: u64,
    /// How often hint holders try to deliver.
    pub hint_interval_ms: u64,
    /// Sloppy quorum: write to fallback nodes when home replicas are down.
    pub sloppy: bool,
    /// Anti-entropy period per node (None: off).
    pub anti_entropy_ms: Option<u64>,
    /// Merkle tree depth.
    pub merkle_depth: u32,
    /// Network settings.
    pub net: NetConfig,
    /// Random seed.
    pub seed: u64,
}

impl ClusterConfig {
    /// The lesson's cluster: 5 nodes, 3 in us-east and 2 in eu-west, every
    /// key on all 5 (`rf = [3, 2]`), last writer wins, blocking read
    /// repair, hints for 5 s, anti-entropy every 2 s.
    pub fn two_regions() -> Self {
        ClusterConfig {
            regions: vec!["us-east".into(), "eu-west".into()],
            nodes_per_region: vec![3, 2],
            rf: vec![3, 2],
            vnodes: 16,
            resolution: Resolution::Lww,
            max_siblings: MAX_SIBLINGS,
            timeout_ms: 1_000,
            read_repair: ReadRepair::Blocking,
            hints: true,
            max_hint_window_ms: 5_000,
            hint_interval_ms: 1_000,
            sloppy: false,
            anti_entropy_ms: Some(2_000),
            merkle_depth: 6,
            net: NetConfig::default(),
            seed: 42,
        }
    }

    /// One region of `nodes` nodes with `n` copies of each key (Dynamo's
    /// setting for the sloppy quorum example).
    pub fn one_region(nodes: usize, n: usize) -> Self {
        ClusterConfig {
            regions: vec!["dc1".into()],
            nodes_per_region: vec![nodes],
            rf: vec![n],
            ..ClusterConfig::two_regions()
        }
    }
}

/// An operation on a CRDT value.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CrdtOp {
    /// Add to a G-counter.
    Incr(u64),
    /// Add an element to an OR-set.
    Add(String),
    /// Remove an element from an OR-set (the dots this replica has seen).
    Remove(String),
}

/// What a request does.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ReqKind {
    /// Read the key.
    Get,
    /// Write a register value; `context` is the clock of what the client
    /// read (vector-clock mode: the new version descends from it).
    Put {
        /// The value.
        value: String,
        /// The causal context from an earlier read.
        context: VClock,
    },
    /// Apply a CRDT operation (the coordinator must be a replica).
    Crdt(CrdtOp),
}

/// A client request.
#[derive(Debug, Clone)]
pub struct Request {
    /// Client id (also the vector-clock actor).
    pub client: u64,
    /// The client's region.
    pub region: usize,
    /// The coordinator (default: a replica in the client's region).
    pub coordinator: Option<NodeId>,
    /// The key.
    pub key: String,
    /// The consistency level.
    pub cl: Cl,
    /// Read, write or CRDT operation.
    pub kind: ReqKind,
    /// Session token: a read must return at least this version.
    pub min_version: Ts,
    /// Session dependencies attached to a write.
    pub deps: Deps,
}

impl Request {
    fn new(client: u64, region: usize, key: &str, cl: Cl, kind: ReqKind) -> Self {
        Request {
            client,
            region,
            coordinator: None,
            key: key.to_string(),
            cl,
            kind,
            min_version: Ts::ZERO,
            deps: Arc::new(BTreeMap::new()),
        }
    }

    /// A read.
    pub fn get(client: u64, region: usize, key: &str, cl: Cl) -> Self {
        Self::new(client, region, key, cl, ReqKind::Get)
    }

    /// A blind write of a register value.
    pub fn put(client: u64, region: usize, key: &str, value: &str, cl: Cl) -> Self {
        let kind = ReqKind::Put {
            value: value.to_string(),
            context: VClock::new(),
        };
        Self::new(client, region, key, cl, kind)
    }

    /// A CRDT operation.
    pub fn crdt(client: u64, region: usize, key: &str, op: CrdtOp, cl: Cl) -> Self {
        Self::new(client, region, key, cl, ReqKind::Crdt(op))
    }

    /// Send it to this coordinator.
    pub fn via(mut self, node: NodeId) -> Self {
        self.coordinator = Some(node);
        self
    }

    /// Attach the causal context of an earlier read (vector-clock mode).
    pub fn with_context(mut self, ctx: VClock) -> Self {
        if let ReqKind::Put { context, .. } = &mut self.kind {
            *context = ctx;
        }
        self
    }

    /// Require at least this version (a session token).
    pub fn at_least(mut self, ts: Ts) -> Self {
        self.min_version = ts;
        self
    }

    /// Attach session dependencies to a write.
    pub fn with_deps(mut self, deps: Deps) -> Self {
        self.deps = deps;
        self
    }
}

/// How a request ended.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Outcome {
    /// The consistency level was met.
    Ok,
    /// Refused: not enough replicas believed up (nothing was written).
    Unavailable,
    /// No answer in time: a write may or may not have been applied.
    Timeout,
    /// Refused: the key already has [`ClusterConfig::max_siblings`] siblings
    /// that this write's context has not seen (nothing was written).
    Conflict,
}

impl Outcome {
    /// `ok`, `unavailable`, `timeout` or `conflict`.
    pub fn as_str(&self) -> &'static str {
        match self {
            Outcome::Ok => "ok",
            Outcome::Unavailable => "unavailable",
            Outcome::Timeout => "timeout",
            Outcome::Conflict => "conflict",
        }
    }
}

/// The result of one request, as the client saw it.
#[derive(Debug, Clone)]
pub struct OpResult {
    /// Request id (also the write id of a register write).
    pub id: u64,
    /// The client.
    pub client: u64,
    /// The key.
    pub key: String,
    /// `get`, `put` or `crdt`.
    pub op: &'static str,
    /// The consistency level.
    pub cl: Cl,
    /// The client's region.
    pub region: usize,
    /// The coordinator.
    pub coordinator: NodeId,
    /// When the client sent it.
    pub start_us: u64,
    /// When the client got the answer.
    pub end_us: u64,
    /// How it ended.
    pub outcome: Outcome,
    /// A read's reconciled answer, or the version a write tried to store.
    pub versions: Vec<Version>,
    /// Replicas that had answered when the coordinator replied.
    pub answered: usize,
    /// Replicas repaired before the reply (blocking read repair).
    pub repaired: usize,
}

impl OpResult {
    /// Client-perceived latency.
    pub fn latency_us(&self) -> u64 {
        self.end_us - self.start_us
    }

    /// The level was met.
    pub fn ok(&self) -> bool {
        self.outcome == Outcome::Ok
    }

    /// The newest timestamp in the answer (or of the written version).
    pub fn ts(&self) -> Ts {
        newest(&self.versions)
    }

    /// The single value read (the newest one if there are siblings).
    pub fn value(&self) -> Option<String> {
        self.versions
            .iter()
            .max_by_key(|v| v.ts)
            .map(|v| v.val.render())
    }

    /// Every sibling's value, oldest first.
    pub fn siblings(&self) -> Vec<String> {
        self.versions.iter().map(|v| v.val.render()).collect()
    }

    /// The merged clock of the answer: the context for a following write.
    pub fn context(&self) -> VClock {
        let mut c = VClock::new();
        for v in &self.versions {
            c.merge(&v.clock);
        }
        c
    }

    /// [`OpResult::context`] in at most `max` entries: the returned
    /// versions' own entries first (so a write with this context replaces
    /// all of them), then the latest others.
    pub fn context_within(&self, max: usize) -> VClock {
        let own: Vec<u64> = self
            .versions
            .iter()
            .filter_map(|v| v.dot)
            .map(|d| d.0)
            .collect();
        self.context().bounded(&own, max)
    }
}

/// What made a replica's state change, for repair accounting.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub enum Cause {
    /// A client write.
    Client,
    /// Blocking read repair (before the reply).
    BlockingRepair,
    /// Background read repair.
    ReadRepair,
    /// A replayed hint.
    Hint,
    /// A sloppy-quorum fallback handing data back to its home replica.
    Handoff,
    /// Anti-entropy (Merkle tree exchange).
    AntiEntropy,
}

impl Cause {
    /// A label for metrics.
    pub fn as_str(&self) -> &'static str {
        match self {
            Cause::Client => "client",
            Cause::BlockingRepair => "blocking_read_repair",
            Cause::ReadRepair => "read_repair",
            Cause::Hint => "hint",
            Cause::Handoff => "handoff",
            Cause::AntiEntropy => "anti_entropy",
        }
    }
}

#[derive(Debug, Clone)]
enum Msg {
    Write {
        req: u64,
        key: String,
        versions: Vec<Version>,
        hint_for: Option<NodeId>,
        cause: Cause,
    },
    Ack {
        req: u64,
        key: String,
        cause: Cause,
        digest: u64,
    },
    Read {
        req: u64,
        key: String,
    },
    ReadResp {
        req: u64,
        versions: Vec<Version>,
    },
}

impl Msg {
    fn kind(&self) -> &'static str {
        match self {
            Msg::Write { .. } => "write",
            Msg::Ack { .. } => "ack",
            Msg::Read { .. } => "read",
            Msg::ReadResp { .. } => "read_response",
        }
    }
}

#[derive(Debug, Clone)]
enum Ev {
    Arrive(u64),
    Deliver { from: NodeId, to: NodeId, msg: Msg },
    Timeout(u64),
    Reply(u64),
    HintTick,
    AeTick(NodeId),
    Wake(u64),
}

#[derive(Debug)]
struct Queued {
    t: u64,
    seq: u64,
    ev: Ev,
}

impl PartialEq for Queued {
    fn eq(&self, o: &Self) -> bool {
        (self.t, self.seq) == (o.t, o.seq)
    }
}
impl Eq for Queued {}
impl PartialOrd for Queued {
    fn partial_cmp(&self, o: &Self) -> Option<Ordering> {
        Some(self.cmp(o))
    }
}
impl Ord for Queued {
    fn cmp(&self, o: &Self) -> Ordering {
        // BinaryHeap is a max-heap: reverse for earliest first.
        (o.t, o.seq).cmp(&(self.t, self.seq))
    }
}

/// A hint: a write a replica missed, kept by the coordinator.
#[derive(Debug, Clone)]
pub struct Hint {
    id: u64,
    /// The replica it is for.
    pub target: NodeId,
    /// The key.
    pub key: String,
    versions: Vec<Version>,
    retry_at: u64,
}

#[derive(Debug, Clone)]
struct Held {
    versions: Vec<Version>,
    retry_at: u64,
}

#[derive(Debug, Clone, Default)]
struct Node {
    store: BTreeMap<String, Vec<Version>>,
    /// Sloppy-quorum writes kept for a home replica: (home, key).
    held_for: BTreeMap<(NodeId, String), Held>,
    hints: Vec<Hint>,
    last_ts: u64,
    skew_us: i64,
    ae_next_peer: usize,
}

impl Node {
    fn read(&self, key: &str, mode: Resolution) -> Vec<Version> {
        let mut out = self.store.get(key).cloned().unwrap_or_default();
        for ((_, k), h) in &self.held_for {
            if k == key {
                for v in &h.versions {
                    merge_into(&mut out, v, mode);
                }
            }
        }
        out
    }
}

#[derive(Debug)]
struct Pending {
    req: Request,
    coord: NodeId,
    start_us: u64,
    targets: Vec<NodeId>,
    live: Vec<NodeId>,
    hint_for: Vec<Option<NodeId>>,
    written: Vec<Version>,
    acked: Vec<NodeId>,
    answers: Vec<(NodeId, Vec<Version>)>,
    replied: bool,
    repairing: Option<(Vec<NodeId>, Vec<Version>)>,
    repaired: usize,
    background_done: bool,
}

impl Pending {
    /// The home replica that target `n` stands in for (sloppy quorum). A
    /// repair must say so too, or the stand-in would keep the copy as its
    /// own: never handed off, never updated, never dropped.
    fn stands_in_for(&self, n: NodeId) -> Option<NodeId> {
        let i = self.targets.iter().position(|t| *t == n)?;
        self.hint_for[i]
    }
}

/// Counters the service exports and the reports read.
#[derive(Debug, Clone, Default)]
pub struct Stats {
    /// Client requests submitted.
    pub requests: u64,
    /// Answered `Unavailable` (fail fast).
    pub unavailable: u64,
    /// Answered `Timeout`.
    pub timeouts: u64,
    /// Answered `Conflict` (too many siblings).
    pub conflicts: u64,
    /// Messages sent between nodes, by kind.
    pub messages: BTreeMap<&'static str, u64>,
    /// Hints stored.
    pub hints_stored: u64,
    /// Hints delivered and acknowledged.
    pub hints_delivered: u64,
    /// Hints not stored because the replica was down longer than the window.
    pub hints_skipped_window: u64,
    /// Sloppy-quorum writes accepted by a fallback for a home replica.
    pub fallback_writes: u64,
    /// Fallback data handed back to its home replica.
    pub handoffs: u64,
    /// Read repair writes sent (blocking and background).
    pub read_repairs_sent: u64,
    /// Replica states changed by each kind of repair.
    pub repaired: BTreeMap<&'static str, u64>,
    /// Anti-entropy sessions run.
    pub ae_sessions: u64,
    /// Merkle hashes compared.
    pub ae_hashes: u64,
    /// Keys exchanged by anti-entropy.
    pub ae_keys: u64,
}

/// What [`Cluster::next_step`] returns.
#[derive(Debug, Clone)]
pub enum Step {
    /// A request finished (at the client).
    Done(OpResult),
    /// A wake-up a driver scheduled with [`Cluster::wake_at`].
    Wake(u64),
}

/// Result of adding a node.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Rebalance {
    /// The new node.
    pub node: NodeId,
    /// Keys stored before.
    pub keys: usize,
    /// Keys whose replica set changed.
    pub moved: usize,
    /// Copies streamed to nodes that did not hold them.
    pub streamed: usize,
    /// Copies dropped by nodes that no longer own them.
    pub dropped: usize,
}

/// The cluster: nodes, network, ring and an event queue on a virtual clock.
pub struct Cluster {
    cfg: ClusterConfig,
    now: u64,
    seq: u64,
    queue: BinaryHeap<Queued>,
    nodes: Vec<Node>,
    ring: Ring,
    /// The network (partitions, delays, drops).
    pub net: Network,
    rng: SplitMix64,
    next_id: u64,
    arriving: HashMap<u64, (Request, NodeId, u64)>,
    pending: HashMap<u64, Pending>,
    replies: HashMap<u64, OpResult>,
    done: VecDeque<OpResult>,
    /// Counters.
    pub stats: Stats,
}

impl Cluster {
    /// A cluster with every node up and no data.
    pub fn new(cfg: ClusterConfig) -> Self {
        assert_eq!(cfg.nodes_per_region.len(), cfg.rf.len(), "rf per region");
        let mut region_of = Vec::new();
        for (r, &n) in cfg.nodes_per_region.iter().enumerate() {
            region_of.extend(std::iter::repeat_n(r, n));
        }
        let ring = Ring::new(region_of.clone(), cfg.rf.clone(), cfg.vnodes);
        let net = Network::new(cfg.net.clone(), region_of.clone());
        let mut c = Cluster {
            now: 0,
            seq: 0,
            queue: BinaryHeap::new(),
            nodes: vec![Node::default(); region_of.len()],
            ring,
            net,
            rng: SplitMix64::new(cfg.seed),
            next_id: 1,
            arriving: HashMap::new(),
            pending: HashMap::new(),
            replies: HashMap::new(),
            done: VecDeque::new(),
            stats: Stats::default(),
            cfg,
        };
        if c.cfg.hints || c.cfg.sloppy {
            let t = c.cfg.hint_interval_ms * 1000;
            c.push(t, Ev::HintTick);
        }
        if let Some(ms) = c.cfg.anti_entropy_ms {
            let n = c.nodes.len() as u64;
            for i in 0..c.nodes.len() {
                // Staggered, so sessions are spread over the period.
                let t = ms * 1000 * (i as u64 + 1) / n;
                c.push(t, Ev::AeTick(i));
            }
        }
        c
    }

    /// The settings.
    pub fn config(&self) -> &ClusterConfig {
        &self.cfg
    }

    /// The ring.
    pub fn ring(&self) -> &Ring {
        &self.ring
    }

    /// Virtual time, microseconds.
    pub fn now(&self) -> u64 {
        self.now
    }

    /// Number of nodes.
    pub fn nodes(&self) -> usize {
        self.nodes.len()
    }

    /// The region of a node.
    pub fn region_of(&self, node: NodeId) -> usize {
        self.ring.region(node)
    }

    /// A node's name: a letter per region and its index there (`a0`, `b1`).
    pub fn node_name(&self, node: NodeId) -> String {
        let r = self.ring.region(node);
        let idx = (0..node).filter(|&m| self.ring.region(m) == r).count();
        format!("{}{}", (b'a' + r as u8) as char, idx)
    }

    /// The node called `name`.
    pub fn node_by_name(&self, name: &str) -> Option<NodeId> {
        (0..self.nodes.len()).find(|&n| self.node_name(n) == name)
    }

    /// The nodes of a region.
    pub fn region_nodes(&self, region: usize) -> Vec<NodeId> {
        (0..self.nodes.len())
            .filter(|&n| self.ring.region(n) == region)
            .collect()
    }

    fn push(&mut self, t: u64, ev: Ev) {
        self.seq += 1;
        self.queue.push(Queued {
            t,
            seq: self.seq,
            ev,
        });
    }

    fn send(&mut self, from: NodeId, to: NodeId, msg: Msg) {
        *self.stats.messages.entry(msg.kind()).or_insert(0) += u64::from(from != to);
        if let Some(at) = self.net.send(from, to, self.now, &mut self.rng) {
            self.push(at, Ev::Deliver { from, to, msg });
        }
    }

    /// Make `node`'s clock run `us` ahead (negative: behind) for timestamps.
    pub fn set_clock_skew(&mut self, node: NodeId, us: i64) {
        self.nodes[node].skew_us = us;
    }

    /// Split the cluster into the two regions.
    pub fn partition_regions(&mut self) {
        let g: Vec<u32> = (0..self.nodes.len())
            .map(|n| self.ring.region(n) as u32)
            .collect();
        self.net.partition(self.now, g);
    }

    /// Partition with an explicit group per node.
    pub fn partition(&mut self, groups: Vec<u32>) {
        self.net.partition(self.now, groups);
    }

    /// Heal any partition.
    pub fn heal(&mut self) {
        self.net.heal(self.now);
    }

    /// Crash a node (unreachable, data kept) or bring it back.
    pub fn set_crashed(&mut self, node: NodeId, crashed: bool) {
        self.net.set_crashed(self.now, node, crashed);
    }

    /// Schedule a [`Step::Wake`] for a driver.
    pub fn wake_at(&mut self, t: u64, token: u64) {
        self.push(t.max(self.now), Ev::Wake(token));
    }

    fn choose_coordinator(&self, req: &Request) -> NodeId {
        let home = self.ring.replicas(&req.key);
        let crdt = matches!(req.kind, ReqKind::Crdt(_));
        if let Some(c) = req.coordinator {
            if !crdt || home.contains(&c) {
                return c;
            }
        }
        // Like a token-aware driver: a home replica in the client's region
        // that accepts connections (a crashed node refuses them, so the
        // driver skips it; a partitioned one does not, so it is not skipped).
        let up = |n: &NodeId| !self.net.crashed(*n);
        home.iter()
            .copied()
            .filter(up)
            .find(|&n| self.ring.region(n) == req.region)
            .or_else(|| self.region_nodes(req.region).into_iter().find(up))
            // The client's whole region is down: any home replica that is up.
            .or_else(|| home.iter().copied().find(up))
            .unwrap_or(home[0])
    }

    /// Send a request now; returns its id. The answer comes back as a
    /// [`Step::Done`] from [`Cluster::next_step`] (or from [`Cluster::exec`]).
    pub fn submit(&mut self, req: Request) -> u64 {
        let id = self.next_id;
        self.next_id += 1;
        self.stats.requests += 1;
        let coord = self.choose_coordinator(&req);
        let hop = self
            .net
            .client_hop(self.ring.region(coord) == req.region, &mut self.rng);
        self.arriving.insert(id, (req, coord, self.now));
        self.push(self.now + hop, Ev::Arrive(id));
        id
    }

    /// Submit and run the cluster until this request is answered. Other
    /// requests that finish meanwhile are kept for [`Cluster::take_done`].
    pub fn exec(&mut self, req: Request) -> OpResult {
        let id = self.submit(req);
        loop {
            match self.next_step(u64::MAX) {
                Some(Step::Done(r)) if r.id == id => return r,
                Some(Step::Done(r)) => self.done.push_back(r),
                Some(Step::Wake(_)) => {}
                None => unreachable!("the queue never empties while a request is open"),
            }
        }
    }

    /// Run for `ms` of virtual time (requests that finish are kept for
    /// [`Cluster::take_done`]).
    pub fn advance(&mut self, ms: u64) {
        let until = self.now + ms * 1000;
        while let Some(s) = self.next_step(until) {
            if let Step::Done(r) = s {
                self.done.push_back(r);
            }
        }
    }

    /// Requests that finished while [`Cluster::exec`] or
    /// [`Cluster::advance`] ran something else.
    pub fn take_done(&mut self) -> Vec<OpResult> {
        self.done.drain(..).collect()
    }

    /// Process events up to `until`; returns at the first finished request
    /// or wake-up, or `None` (with the clock at `until`) when nothing is left
    /// before it.
    pub fn next_step(&mut self, until: u64) -> Option<Step> {
        loop {
            match self.queue.peek() {
                Some(q) if q.t <= until => {}
                _ => {
                    if until != u64::MAX {
                        self.now = self.now.max(until);
                    }
                    return None;
                }
            }
            let q = self.queue.pop().expect("peeked");
            self.now = q.t;
            match q.ev {
                Ev::Arrive(id) => self.arrive(id),
                Ev::Deliver { from, to, msg } => self.deliver(from, to, msg),
                Ev::Timeout(id) => self.timeout(id),
                Ev::Reply(id) => {
                    if let Some(r) = self.replies.remove(&id) {
                        return Some(Step::Done(r));
                    }
                }
                Ev::HintTick => self.hint_tick(),
                Ev::AeTick(n) => self.ae_tick(n),
                Ev::Wake(t) => return Some(Step::Wake(t)),
            }
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn finish(
        &mut self,
        id: u64,
        req: &Request,
        coord: NodeId,
        start: u64,
        outcome: Outcome,
        versions: Vec<Version>,
        answered: usize,
        repaired: usize,
    ) {
        let same = self.ring.region(coord) == req.region;
        let end = self.now + self.net.client_hop(same, &mut self.rng);
        self.finish_at(
            id, req, coord, start, outcome, versions, answered, repaired, end,
        );
    }

    #[allow(clippy::too_many_arguments)]
    fn finish_at(
        &mut self,
        id: u64,
        req: &Request,
        coord: NodeId,
        start: u64,
        outcome: Outcome,
        versions: Vec<Version>,
        answered: usize,
        repaired: usize,
        end: u64,
    ) {
        match outcome {
            Outcome::Unavailable => self.stats.unavailable += 1,
            Outcome::Timeout => self.stats.timeouts += 1,
            Outcome::Conflict => self.stats.conflicts += 1,
            Outcome::Ok => {}
        }
        let op = match req.kind {
            ReqKind::Get => "get",
            ReqKind::Put { .. } => "put",
            ReqKind::Crdt(_) => "crdt",
        };
        self.replies.insert(
            id,
            OpResult {
                id,
                client: req.client,
                key: req.key.clone(),
                op,
                cl: req.cl,
                region: req.region,
                coordinator: coord,
                start_us: start,
                end_us: end,
                outcome,
                versions,
                answered,
                repaired,
            },
        );
        self.push(end, Ev::Reply(id));
    }

    /// The replicas a request goes to, with the home replica each fallback
    /// stands in for (sloppy quorum only).
    fn targets(&self, coord: NodeId, key: &str) -> (Vec<NodeId>, Vec<Option<NodeId>>) {
        let home = self.ring.replicas(key);
        if !self.cfg.sloppy {
            let n = home.len();
            return (home, vec![None; n]);
        }
        let up = |n: NodeId| self.net.believes_up(coord, n, self.now);
        let pref = self.ring.preference_list(key);
        let mut used: BTreeSet<NodeId> = home.iter().copied().collect();
        let mut targets = Vec::new();
        let mut hint_for = Vec::new();
        for &h in &home {
            if up(h) {
                targets.push(h);
                hint_for.push(None);
                continue;
            }
            // The next healthy node on the ring, same region first.
            let region = self.ring.region(h);
            let pick = pref
                .iter()
                .copied()
                .find(|&f| !used.contains(&f) && up(f) && self.ring.region(f) == region)
                .or_else(|| pref.iter().copied().find(|&f| !used.contains(&f) && up(f)));
            match pick {
                Some(f) => {
                    used.insert(f);
                    targets.push(f);
                    hint_for.push(Some(h));
                }
                None => {
                    targets.push(h);
                    hint_for.push(None);
                }
            }
        }
        (targets, hint_for)
    }

    fn rf(&self) -> Vec<usize> {
        self.ring.rf()
    }

    fn satisfied(&self, cl: Cl, responders: &[NodeId], region: usize) -> bool {
        let ring = &self.ring;
        cl.satisfied(responders, |n| ring.region(n), &self.rf(), region)
    }

    fn arrive(&mut self, id: u64) {
        let Some((req, coord, start)) = self.arriving.remove(&id) else {
            return;
        };
        if self.net.crashed(coord) {
            // Nobody answers: the client gives up after its timeout.
            let at = start + self.cfg.timeout_ms * 1000;
            self.finish_at(
                id,
                &req,
                coord,
                start,
                Outcome::Timeout,
                Vec::new(),
                0,
                0,
                at,
            );
            return;
        }
        let (targets, hint_for) = self.targets(coord, &req.key);
        let region = self.ring.region(coord);
        let live: Vec<NodeId> = targets
            .iter()
            .copied()
            .filter(|&n| self.net.believes_up(coord, n, self.now))
            .collect();
        if !self.satisfied(req.cl, &live, region) {
            self.finish(
                id,
                &req,
                coord,
                start,
                Outcome::Unavailable,
                Vec::new(),
                0,
                0,
            );
            return;
        }
        if self.too_many_siblings(coord, &req) {
            self.finish(id, &req, coord, start, Outcome::Conflict, Vec::new(), 0, 0);
            return;
        }
        let mut written = Vec::new();
        match &req.kind {
            ReqKind::Get => {
                for &t in &targets {
                    self.send(
                        coord,
                        t,
                        Msg::Read {
                            req: id,
                            key: req.key.clone(),
                        },
                    );
                }
            }
            kind => {
                let v = self.make_version(id, coord, &req, kind);
                written.push(v.clone());
                for (i, &t) in targets.iter().enumerate() {
                    if self.net.believes_up(coord, t, self.now) {
                        let msg = Msg::Write {
                            req: id,
                            key: req.key.clone(),
                            versions: vec![v.clone()],
                            hint_for: hint_for[i],
                            cause: Cause::Client,
                        };
                        self.send(coord, t, msg);
                    } else {
                        self.maybe_hint(coord, hint_for[i].unwrap_or(t), &req.key, vec![v.clone()]);
                    }
                }
            }
        }
        self.push(self.now + self.cfg.timeout_ms * 1000, Ev::Timeout(id));
        self.pending.insert(
            id,
            Pending {
                req,
                coord,
                start_us: start,
                targets,
                live,
                hint_for,
                written,
                acked: Vec::new(),
                answers: Vec::new(),
                replied: false,
                repairing: None,
                repaired: 0,
                background_done: false,
            },
        );
    }

    /// Would this write be one sibling too many in the coordinator's own
    /// copy? The siblings its context has seen do not count: it replaces
    /// them.
    fn too_many_siblings(&self, coord: NodeId, req: &Request) -> bool {
        let ReqKind::Put { context, .. } = &req.kind else {
            return false;
        };
        if self.cfg.resolution != Resolution::VectorClock {
            return false;
        }
        let stay = self.nodes[coord]
            .read(&req.key, self.cfg.resolution)
            .iter()
            .filter(|v| v.dot.is_none_or(|d| !context.covers(d)))
            .count();
        stay >= self.cfg.max_siblings
    }

    fn make_version(&mut self, id: u64, coord: NodeId, req: &Request, kind: &ReqKind) -> Version {
        let node = &mut self.nodes[coord];
        let clock_now = (self.now as i64 + node.skew_us).max(1) as u64;
        let micros = clock_now.max(node.last_ts + 1);
        node.last_ts = micros;
        let ts = Ts {
            micros,
            node: coord as u32,
        };
        match kind {
            ReqKind::Put { value, context } => {
                // Request ids only go up, so they are a counter per client
                // without a table of clients to keep.
                let mut clock = context.clone();
                clock.bump(req.client, id);
                Version {
                    val: Val::Str(value.clone()),
                    ts,
                    clock,
                    dot: Some((req.client, id)),
                    deps: req.deps.clone(),
                    write_id: id,
                }
            }
            ReqKind::Crdt(op) => {
                // A state-based CRDT: apply the operation to this replica's
                // state and ship the whole state.
                let local = self.nodes[coord].read(&req.key, self.cfg.resolution);
                let mut val = match (op, local.first().map(|v| &v.val)) {
                    (CrdtOp::Incr(_), Some(Val::Counter(c))) => Val::Counter(c.clone()),
                    (CrdtOp::Incr(_), _) => Val::Counter(GCounter::new()),
                    (_, Some(Val::Set(s))) => Val::Set(s.clone()),
                    _ => Val::Set(OrSet::new()),
                };
                match (&mut val, op) {
                    (Val::Counter(c), CrdtOp::Incr(n)) => c.increment(coord as u32, *n),
                    (Val::Set(s), CrdtOp::Add(e)) => {
                        s.add(coord as u32, e);
                    }
                    (Val::Set(s), CrdtOp::Remove(e)) => {
                        s.remove(e);
                    }
                    _ => unreachable!("value type chosen from the operation"),
                }
                Version {
                    val,
                    ts,
                    clock: VClock::new(),
                    dot: None,
                    deps: req.deps.clone(),
                    write_id: 0,
                }
            }
            ReqKind::Get => unreachable!("reads make no version"),
        }
    }

    fn maybe_hint(&mut self, holder: NodeId, target: NodeId, key: &str, versions: Vec<Version>) {
        if !self.cfg.hints || holder == target {
            return;
        }
        if let Some(since) = self.net.believed_down_since(holder, target, self.now) {
            if self.now.saturating_sub(since) > self.cfg.max_hint_window_ms * 1000 {
                self.stats.hints_skipped_window += 1;
                return;
            }
        }
        self.stats.hints_stored += 1;
        let id = self.next_id;
        self.next_id += 1;
        self.nodes[holder].hints.push(Hint {
            id,
            target,
            key: key.to_string(),
            versions,
            retry_at: 0,
        });
    }

    fn deliver(&mut self, from: NodeId, to: NodeId, msg: Msg) {
        if self.net.crashed(to) {
            return;
        }
        let mode = self.cfg.resolution;
        match msg {
            Msg::Write {
                req,
                key,
                versions,
                hint_for,
                cause,
            } => {
                let node = &mut self.nodes[to];
                let mut changed = false;
                match hint_for {
                    Some(home) if home != to => {
                        self.stats.fallback_writes += u64::from(cause == Cause::Client);
                        let h = node.held_for.entry((home, key.clone())).or_insert(Held {
                            versions: Vec::new(),
                            retry_at: 0,
                        });
                        for v in &versions {
                            changed |= merge_into(&mut h.versions, v, mode);
                        }
                    }
                    _ => {
                        let held = node.store.entry(key.clone()).or_default();
                        for v in &versions {
                            changed |= merge_into(held, v, mode);
                        }
                    }
                }
                if changed && cause != Cause::Client {
                    *self.stats.repaired.entry(cause.as_str()).or_insert(0) += 1;
                }
                if matches!(
                    cause,
                    Cause::Client | Cause::BlockingRepair | Cause::Hint | Cause::Handoff
                ) {
                    let ack = Msg::Ack {
                        req,
                        key,
                        cause,
                        digest: digest(&versions),
                    };
                    self.send(to, from, ack);
                }
            }
            Msg::Ack {
                req,
                key,
                cause,
                digest: d,
            } => match cause {
                Cause::Client => self.on_write_ack(req, from),
                Cause::BlockingRepair => self.on_repair_ack(req, from),
                Cause::Hint => {
                    let before = self.nodes[to].hints.len();
                    self.nodes[to].hints.retain(|h| h.id != req);
                    self.stats.hints_delivered += (before - self.nodes[to].hints.len()) as u64;
                }
                Cause::Handoff => {
                    let k = (from, key);
                    if self.nodes[to]
                        .held_for
                        .get(&k)
                        .is_some_and(|h| digest(&h.versions) == d)
                    {
                        self.nodes[to].held_for.remove(&k);
                        self.stats.handoffs += 1;
                    }
                }
                _ => {}
            },
            Msg::Read { req, key } => {
                let versions = self.nodes[to].read(&key, mode);
                self.send(to, from, Msg::ReadResp { req, versions });
            }
            Msg::ReadResp { req, versions } => self.on_read_resp(req, from, versions),
        }
    }

    fn on_write_ack(&mut self, id: u64, from: NodeId) {
        let Some(p) = self.pending.get_mut(&id) else {
            return;
        };
        if !p.acked.contains(&from) {
            p.acked.push(from);
        }
        let all = p.acked.len() == p.targets.len();
        if !p.replied {
            let region = self.ring.region(p.coord);
            let (cl, acked) = (p.req.cl, p.acked.clone());
            if self.satisfied(cl, &acked, region) {
                let p = self.pending.get_mut(&id).expect("pending");
                p.replied = true;
                let (req, coord, start, written, n) = (
                    p.req.clone(),
                    p.coord,
                    p.start_us,
                    p.written.clone(),
                    p.acked.len(),
                );
                self.finish(id, &req, coord, start, Outcome::Ok, written, n, 0);
            }
        }
        if all {
            self.pending.remove(&id);
        }
    }

    fn on_read_resp(&mut self, id: u64, from: NodeId, versions: Vec<Version>) {
        let mode = self.cfg.resolution;
        let Some(p) = self.pending.get_mut(&id) else {
            return;
        };
        if p.answers.iter().any(|(n, _)| *n == from) {
            return;
        }
        p.answers.push((from, versions));
        let all = p.answers.len() == p.targets.len();
        if !p.replied && p.repairing.is_none() {
            let responders: Vec<NodeId> = p.answers.iter().map(|(n, _)| *n).collect();
            let region = self.ring.region(p.coord);
            let cl = p.req.cl;
            if self.satisfied(cl, &responders, region) {
                let p = self.pending.get_mut(&id).expect("pending");
                let merged = reconcile(p.answers.iter().map(|(_, v)| v.as_slice()), mode);
                if newest(&merged) >= p.req.min_version {
                    let d = digest(&merged);
                    let stale: Vec<(NodeId, Option<NodeId>)> = p
                        .answers
                        .iter()
                        .filter(|(_, v)| digest(v) != d)
                        .map(|(n, _)| (*n, p.stands_in_for(*n)))
                        .collect();
                    if self.cfg.read_repair == ReadRepair::Blocking && !stale.is_empty() {
                        let waiting = stale.iter().map(|(n, _)| *n).collect();
                        p.repairing = Some((waiting, merged.clone()));
                        p.repaired = stale.len();
                        let (coord, key) = (p.coord, p.req.key.clone());
                        for (n, hint_for) in stale {
                            self.stats.read_repairs_sent += 1;
                            let msg = Msg::Write {
                                req: id,
                                key: key.clone(),
                                versions: merged.clone(),
                                hint_for,
                                cause: Cause::BlockingRepair,
                            };
                            self.send(coord, n, msg);
                        }
                    } else {
                        p.replied = true;
                        let (req, coord, start, n) =
                            (p.req.clone(), p.coord, p.start_us, p.answers.len());
                        self.finish(id, &req, coord, start, Outcome::Ok, merged, n, 0);
                    }
                } else if p.live.iter().all(|n| p.answers.iter().any(|(a, _)| a == n)) {
                    // Every replica believed up answered and none is new
                    // enough for the session: refuse rather than go back in
                    // time (waiting for the timeout would not help).
                    p.replied = true;
                    let (req, coord, start, n) =
                        (p.req.clone(), p.coord, p.start_us, p.answers.len());
                    self.finish(
                        id,
                        &req,
                        coord,
                        start,
                        Outcome::Unavailable,
                        Vec::new(),
                        n,
                        0,
                    );
                }
            }
        }
        if all {
            self.background_repair(id);
        }
    }

    fn on_repair_ack(&mut self, id: u64, from: NodeId) {
        let Some(p) = self.pending.get_mut(&id) else {
            return;
        };
        let Some((waiting, merged)) = &mut p.repairing else {
            return;
        };
        waiting.retain(|&n| n != from);
        if waiting.is_empty() && !p.replied {
            let merged = merged.clone();
            p.replied = true;
            let (req, coord, start, n, rep) = (
                p.req.clone(),
                p.coord,
                p.start_us,
                p.answers.len(),
                p.repaired,
            );
            self.finish(id, &req, coord, start, Outcome::Ok, merged, n, rep);
            if self.pending.get(&id).is_some_and(|p| p.background_done) {
                self.pending.remove(&id);
            }
        }
    }

    /// Repair, after the reply, every answering replica that was behind.
    fn background_repair(&mut self, id: u64) {
        let mode = self.cfg.resolution;
        let Some(p) = self.pending.get_mut(&id) else {
            return;
        };
        if p.background_done {
            return;
        }
        p.background_done = true;
        if self.cfg.read_repair != ReadRepair::Off && !p.answers.is_empty() {
            let merged = reconcile(p.answers.iter().map(|(_, v)| v.as_slice()), mode);
            let d = digest(&merged);
            let mut stale: Vec<(NodeId, Option<NodeId>)> = p
                .answers
                .iter()
                .filter(|(_, v)| digest(v) != d)
                .map(|(n, _)| (*n, p.stands_in_for(*n)))
                .collect();
            if let Some((waiting, _)) = &p.repairing {
                // Those are being repaired before the reply already.
                let repairing: Vec<NodeId> = waiting.clone();
                stale.retain(|(n, _)| !repairing.contains(n));
            }
            let (coord, key) = (p.coord, p.req.key.clone());
            for (n, hint_for) in stale {
                self.stats.read_repairs_sent += 1;
                let msg = Msg::Write {
                    req: 0,
                    key: key.clone(),
                    versions: merged.clone(),
                    hint_for,
                    cause: Cause::ReadRepair,
                };
                self.send(coord, n, msg);
            }
        }
        if self.pending.get(&id).is_some_and(|p| p.replied) {
            self.pending.remove(&id);
        }
    }

    fn timeout(&mut self, id: u64) {
        let Some(p) = self.pending.get(&id) else {
            return;
        };
        let is_read = matches!(p.req.kind, ReqKind::Get);
        if !p.replied {
            let (req, coord, start, written, n) = (
                p.req.clone(),
                p.coord,
                p.start_us,
                p.written.clone(),
                p.acked.len().max(p.answers.len()),
            );
            self.pending.get_mut(&id).expect("pending").replied = true;
            self.finish(id, &req, coord, start, Outcome::Timeout, written, n, 0);
        }
        if is_read {
            self.background_repair(id);
        } else {
            // Hint every replica that was sent the write and never
            // acknowledged it (Cassandra does this even when the level was
            // met). Replicas believed down were hinted when the write
            // arrived and are not hinted twice
            // (`regression_hint_stored_twice_for_a_replica_believed_down`).
            let p = self.pending.get(&id).expect("pending");
            let missing: Vec<(NodeId, Option<NodeId>)> = p
                .targets
                .iter()
                .zip(&p.hint_for)
                .filter(|(t, _)| !p.acked.contains(t) && p.live.contains(t))
                .map(|(t, h)| (*t, *h))
                .collect();
            let (coord, key, written) = (p.coord, p.req.key.clone(), p.written.clone());
            for (t, h) in missing {
                self.maybe_hint(coord, h.unwrap_or(t), &key, written.clone());
            }
        }
        self.pending.remove(&id);
    }

    fn hint_tick(&mut self) {
        let retry = 2 * self.cfg.timeout_ms * 1000;
        for n in 0..self.nodes.len() {
            if self.net.crashed(n) {
                continue;
            }
            let mut sends = Vec::new();
            for h in &mut self.nodes[n].hints {
                if self.now >= h.retry_at && self.net.believes_up(n, h.target, self.now) {
                    h.retry_at = self.now + retry;
                    sends.push((h.target, h.id, h.key.clone(), h.versions.clone()));
                }
            }
            for ((home, key), held) in &mut self.nodes[n].held_for {
                if self.now >= held.retry_at && self.net.believes_up(n, *home, self.now) {
                    held.retry_at = self.now + retry;
                    sends.push((*home, u64::MAX, key.clone(), held.versions.clone()));
                }
            }
            for (to, hid, key, versions) in sends {
                let cause = if hid == u64::MAX {
                    Cause::Handoff
                } else {
                    Cause::Hint
                };
                let msg = Msg::Write {
                    req: if hid == u64::MAX { 0 } else { hid },
                    key,
                    versions,
                    hint_for: None,
                    cause,
                };
                self.send(n, to, msg);
            }
        }
        let t = self.now + self.cfg.hint_interval_ms * 1000;
        self.push(t, Ev::HintTick);
    }

    fn ae_tick(&mut self, n: NodeId) {
        let Some(ms) = self.cfg.anti_entropy_ms else {
            return;
        };
        let count = self.nodes.len();
        if count > 1 && !self.net.crashed(n) {
            let k = self.nodes[n].ae_next_peer % (count - 1);
            self.nodes[n].ae_next_peer += 1;
            let peer = if k >= n { k + 1 } else { k };
            if self.net.reachable(n, peer) && self.net.believes_up(n, peer, self.now) {
                self.anti_entropy(n, peer);
            }
        }
        let t = self.now + ms * 1000;
        self.push(t, Ev::AeTick(n));
    }

    /// One anti-entropy session between `a` and `b`: build Merkle trees of
    /// the keys both replicate, find the differing leaves, and push each
    /// side's versions of the differing keys to the other. The tree exchange
    /// costs `depth` round trips before the repairs are sent. Returns the
    /// number of keys exchanged.
    pub fn anti_entropy(&mut self, a: NodeId, b: NodeId) -> usize {
        let depth = self.cfg.merkle_depth;
        let mut shared: BTreeSet<String> = BTreeSet::new();
        for k in self.nodes[a].store.keys().chain(self.nodes[b].store.keys()) {
            let reps = self.ring.replicas(k);
            if reps.contains(&a) && reps.contains(&b) {
                shared.insert(k.clone());
            }
        }
        let entries = |node: &Node| -> Vec<(String, u64)> {
            shared
                .iter()
                .filter_map(|k| node.store.get(k).map(|v| (k.clone(), digest(v))))
                .collect()
        };
        let ea = entries(&self.nodes[a]);
        let eb = entries(&self.nodes[b]);
        let ta = MerkleTree::build(ea.iter().map(|(k, d)| (k.as_str(), *d)), depth);
        let tb = MerkleTree::build(eb.iter().map(|(k, d)| (k.as_str(), *d)), depth);
        let (leaves, compared) = ta.diff(&tb);
        self.stats.ae_sessions += 1;
        self.stats.ae_hashes += compared;
        if leaves.is_empty() {
            return 0;
        }
        let leafset: BTreeSet<usize> = leaves.into_iter().collect();
        let mut exchange = 0;
        // The tree exchange: `depth` round trips before any repair is sent.
        let mut delay = 0;
        for _ in 0..depth.max(1) {
            delay += self.net.latency(a, b, &mut self.rng) + self.net.latency(b, a, &mut self.rng);
        }
        for k in shared
            .iter()
            .filter(|k| leafset.contains(&leaf_of(k, depth)))
        {
            let va = self.nodes[a].store.get(k).cloned().unwrap_or_default();
            let vb = self.nodes[b].store.get(k).cloned().unwrap_or_default();
            if digest(&va) == digest(&vb) {
                continue;
            }
            exchange += 1;
            for (from, to, vs) in [(a, b, va), (b, a, vb)] {
                if vs.is_empty() {
                    continue;
                }
                *self.stats.messages.entry("write").or_insert(0) += 1;
                if let Some(at) = self.net.send(from, to, self.now + delay, &mut self.rng) {
                    let msg = Msg::Write {
                        req: 0,
                        key: k.clone(),
                        versions: vs,
                        hint_for: None,
                        cause: Cause::AntiEntropy,
                    };
                    self.push(at, Ev::Deliver { from, to, msg });
                }
            }
        }
        self.stats.ae_keys += exchange as u64;
        exchange
    }

    /// Run one anti-entropy session between every reachable pair now
    /// (`POST /admin/anti-entropy`). Returns keys exchanged.
    pub fn anti_entropy_round(&mut self) -> usize {
        let mut total = 0;
        for a in 0..self.nodes.len() {
            for b in a + 1..self.nodes.len() {
                if self.net.reachable(a, b) {
                    total += self.anti_entropy(a, b);
                }
            }
        }
        total
    }

    /// What `node` stores for `key` (its own data, not fallback copies).
    pub fn replica_versions(&self, node: NodeId, key: &str) -> Vec<Version> {
        self.nodes[node].store.get(key).cloned().unwrap_or_default()
    }

    /// Every key any node stores, sorted.
    pub fn keys(&self) -> Vec<String> {
        let mut ks: BTreeSet<String> = BTreeSet::new();
        for n in &self.nodes {
            ks.extend(n.store.keys().cloned());
            ks.extend(n.held_for.keys().map(|(_, k)| k.clone()));
        }
        ks.into_iter().collect()
    }

    /// Keys whose home replicas do not all hold the same state.
    pub fn divergent_keys(&self) -> Vec<String> {
        self.keys()
            .into_iter()
            .filter(|k| !self.converged(k))
            .collect()
    }

    /// Do the key's home replicas all hold the same versions?
    pub fn converged(&self, key: &str) -> bool {
        let home = self.ring.replicas(key);
        let mut held = home.iter().map(|&n| digest(&self.replica_versions(n, key)));
        let first = held.next();
        held.all(|d| Some(d) == first)
    }

    /// The oldest newest-timestamp among a key's home replicas (all replicas
    /// have at least this version).
    pub fn min_replica_ts(&self, key: &str) -> Ts {
        self.ring
            .replicas(key)
            .iter()
            .map(|&n| newest(&self.replica_versions(n, key)))
            .min()
            .unwrap_or(Ts::ZERO)
    }

    /// The newest timestamp any replica holds for a key.
    pub fn max_replica_ts(&self, key: &str) -> Ts {
        self.ring
            .replicas(key)
            .iter()
            .map(|&n| newest(&self.replica_versions(n, key)))
            .max()
            .unwrap_or(Ts::ZERO)
    }

    /// Hints waiting, per holder.
    pub fn pending_hints(&self) -> usize {
        self.nodes.iter().map(|n| n.hints.len()).sum()
    }

    /// Fallback copies waiting to be handed off.
    pub fn pending_handoffs(&self) -> usize {
        self.nodes.iter().map(|n| n.held_for.len()).sum()
    }

    /// Add a node in `region` and stream it the keys it now owns; nodes that
    /// no longer own a key drop it. Streaming is instant here (a real
    /// cluster streams in the background while the new node already receives
    /// writes for its ranges).
    pub fn add_node(&mut self, region: usize) -> Rebalance {
        let keys = self.keys();
        let old = self.ring.clone();
        let node = self.ring.add_node(region);
        self.net.add_node(region);
        self.nodes.push(Node::default());
        let mode = self.cfg.resolution;
        let (mut moved, mut streamed, mut dropped) = (0, 0, 0);
        for k in &keys {
            let before = old.replicas(k);
            let after = self.ring.replicas(k);
            if before == after {
                continue;
            }
            moved += 1;
            let merged = reconcile(
                before.iter().map(|&n| {
                    self.nodes[n]
                        .store
                        .get(k)
                        .map(|v| v.as_slice())
                        .unwrap_or(&[])
                }),
                mode,
            );
            for &n in after.iter().filter(|n| !before.contains(n)) {
                self.nodes[n].store.insert(k.clone(), merged.clone());
                streamed += 1;
            }
            for &n in before.iter().filter(|n| !after.contains(n)) {
                if self.nodes[n].store.remove(k).is_some() {
                    dropped += 1;
                }
            }
        }
        Rebalance {
            node,
            keys: keys.len(),
            moved,
            streamed,
            dropped,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn quiet() -> ClusterConfig {
        ClusterConfig {
            anti_entropy_ms: None,
            ..ClusterConfig::two_regions()
        }
    }

    #[test]
    fn levels_block_for_the_right_number_of_replicas() {
        let rf = [3, 2];
        assert_eq!(Cl::One.block_for(&rf, 0), (1, 0));
        assert_eq!(Cl::Quorum.block_for(&rf, 1), (3, 0));
        assert_eq!(Cl::All.block_for(&rf, 0), (5, 0));
        assert_eq!(Cl::LocalQuorum.block_for(&rf, 0), (0, 2));
        assert_eq!(Cl::LocalQuorum.block_for(&rf, 1), (0, 2));
        let region = |n: NodeId| if n < 3 { 0 } else { 1 };
        // Two remote acks do not make a LOCAL_QUORUM in us-east.
        assert!(!Cl::LocalQuorum.satisfied(&[3, 4], region, &rf, 0));
        assert!(Cl::LocalQuorum.satisfied(&[3, 4], region, &rf, 1));
        assert!(Cl::Quorum.satisfied(&[0, 3, 4], region, &rf, 0));
        for s in ["one", "QUORUM", "all", "local_quorum"] {
            assert_eq!(Cl::parse(s).unwrap().as_str(), s.to_ascii_lowercase());
        }
        assert_eq!(Cl::parse("two"), None);
    }

    #[test]
    fn lost_messages_become_timeouts_and_repair_converges_the_replicas() {
        let mut cfg = ClusterConfig::two_regions();
        cfg.net.drop_prob = 0.2;
        let mut c = Cluster::new(cfg);
        let mut timeouts = 0;
        for i in 0..200 {
            let key = format!("k{i}");
            let r = c.exec(Request::put(1, 0, &key, "v", Cl::Quorum).via(0));
            if r.outcome == Outcome::Timeout {
                timeouts += 1;
            }
        }
        // A lost request or ack is indistinguishable from a slow replica: the
        // coordinator can only time out (an unknown outcome, never "failed").
        assert!(c.net.dropped > 0);
        assert!(timeouts > 0, "with 20% loss some QUORUM writes miss 3 acks");
        c.net.cfg.drop_prob = 0.0;
        c.advance(10_000);
        // Hints and anti-entropy bring every replica of every key back in line.
        assert_eq!(c.divergent_keys(), Vec::<String>::new());
    }

    #[test]
    fn quorum_write_then_quorum_read_from_the_other_region() {
        let mut c = Cluster::new(quiet());
        let w = c.exec(Request::put(1, 0, "k", "v1", Cl::Quorum).via(0));
        assert!(w.ok());
        // us-east has 3 replicas: a QUORUM write needs no cross-region ack.
        assert!(w.latency_us() < 5_000, "{}", w.latency_us());
        let r = c.exec(Request::get(2, 1, "k", Cl::Quorum).via(3));
        assert_eq!(r.value().as_deref(), Some("v1"));
        // eu-west has only 2: it needs one us-east answer (a round trip).
        assert!(r.latency_us() > 70_000, "{}", r.latency_us());
        assert_eq!(c.node_name(3), "b0");
        assert_eq!(c.node_by_name("a2"), Some(2));
    }

    #[test]
    fn partition_makes_quorum_unavailable_on_the_minority_side() {
        let mut c = Cluster::new(quiet());
        c.exec(Request::put(1, 0, "k", "v1", Cl::All).via(0));
        c.partition_regions();
        // Before the detector notices: the request times out.
        let early = c.exec(Request::put(2, 1, "k", "v2", Cl::Quorum).via(3));
        assert_eq!(early.outcome, Outcome::Timeout);
        c.advance(1_000);
        // After: it fails fast, without sending anything.
        let late = c.exec(Request::put(2, 1, "k", "v3", Cl::Quorum).via(3));
        assert_eq!(late.outcome, Outcome::Unavailable);
        assert!(late.latency_us() < 5_000);
        // The majority side still works, and LOCAL_QUORUM works on both.
        assert!(c
            .exec(Request::put(1, 0, "k", "v4", Cl::Quorum).via(0))
            .ok());
        assert!(c
            .exec(Request::put(2, 1, "k", "v5", Cl::LocalQuorum).via(3))
            .ok());
        assert_eq!(
            c.exec(Request::get(1, 0, "k", Cl::All).via(0)).outcome,
            Outcome::Unavailable
        );
    }

    #[test]
    fn hints_repair_a_replica_after_the_partition_heals() {
        let mut c = Cluster::new(quiet());
        c.partition_regions();
        c.advance(1_500);
        let w = c.exec(Request::put(1, 0, "k", "east", Cl::Quorum).via(0));
        assert!(w.ok());
        assert!(c.pending_hints() >= 2, "hints for b0 and b1");
        assert_eq!(c.replica_versions(3, "k"), vec![]);
        c.heal();
        c.advance(3_000);
        assert_eq!(c.pending_hints(), 0);
        assert_eq!(c.replica_versions(3, "k")[0].val, Val::Str("east".into()));
        assert!(c.divergent_keys().is_empty());
        assert!(c.stats.hints_delivered >= 2);
    }

    #[test]
    fn blocking_read_repair_fixes_stale_replicas_before_replying() {
        let mut c = Cluster::new(ClusterConfig {
            hints: false,
            ..quiet()
        });
        // b1 misses a write.
        c.set_crashed(4, true);
        c.exec(Request::put(1, 0, "k", "v1", Cl::Quorum).via(0));
        c.set_crashed(4, false);
        c.advance(2_000);
        let r = c.exec(Request::get(2, 1, "k", Cl::All).via(3));
        assert_eq!(r.value().as_deref(), Some("v1"));
        assert_eq!(r.repaired, 1);
        assert_eq!(c.replica_versions(4, "k").len(), 1);
        assert_eq!(c.stats.repaired.get("blocking_read_repair"), Some(&1));
    }

    #[test]
    fn crdt_ops_merge_across_a_partition() {
        let mut c = Cluster::new(quiet());
        c.partition_regions();
        c.advance(1_500);
        for _ in 0..3 {
            assert!(c
                .exec(Request::crdt(1, 0, "likes", CrdtOp::Incr(1), Cl::LocalQuorum).via(0))
                .ok());
        }
        for _ in 0..2 {
            assert!(c
                .exec(Request::crdt(2, 1, "likes", CrdtOp::Incr(1), Cl::LocalQuorum).via(3))
                .ok());
        }
        c.heal();
        c.advance(3_000);
        let r = c.exec(Request::get(1, 0, "likes", Cl::All));
        assert_eq!(r.value().as_deref(), Some("5"));
    }

    #[test]
    fn adding_a_node_streams_only_the_moved_keys() {
        let mut cfg = quiet();
        cfg.nodes_per_region = vec![6, 6];
        let mut c = Cluster::new(cfg);
        for i in 0..200 {
            assert!(c
                .exec(Request::put(1, 0, &format!("k{i}"), "v", Cl::All))
                .ok());
        }
        let rb = c.add_node(0);
        assert_eq!(rb.keys, 200);
        assert!(rb.moved > 0 && rb.moved < 200, "{rb:?}");
        assert_eq!(rb.streamed, rb.dropped);
        for i in 0..200 {
            let r = c.exec(Request::get(2, 0, &format!("k{i}"), Cl::Quorum));
            assert_eq!(r.value().as_deref(), Some("v"));
        }
        assert!(c.divergent_keys().is_empty());
    }
}
