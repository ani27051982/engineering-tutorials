//! The partitioned key-value store: a placement driver (the metadata
//! service that owns the routing table) and storage nodes that hold
//! partition replicas, as one deterministic state machine.
//!
//! * A key belongs to partition `hash(key) mod P`; `P` never changes.
//! * The **routing table** maps each partition to its replicas (the first
//!   is the leader) and an **epoch** that goes up every time the
//!   partition's owner or membership changes. Its `version` goes up on
//!   every change, so a client can tell its cached copy is old.
//! * Writes go to the leader, which applies them to every follower
//!   (synchronous replication) before answering.
//! * Every node holds a **lease** renewed by its heartbeat; a leader whose
//!   lease ran out refuses requests. The placement driver declares a node
//!   dead only after `failure_timeout_ms > lease_ms`, so the old leader has
//!   stopped serving before a follower is promoted.
//!
//! **Moving a partition online** ([`Cluster::start_migration`] and the
//! steps after it):
//!
//! 1. *Snapshot copy*: the target gets an importing replica; entries are
//!    copied from the leader in key order, a chunk at a time, while the
//!    leader keeps serving. Every write from now on is also appended to a
//!    migration log.
//! 2. *Log catch-up*: the log is replayed on the target, newer version
//!    wins (so a write that the copy already saw is not undone).
//! 3. *Write freeze*: when the log is drained the leader stops accepting
//!    writes for this one partition (`TRY_AGAIN`); reads go on. If writes
//!    arrive faster than the copy budget lets the log drain, the rest is
//!    replayed in one step after [`MAX_CATCH_UP_STEPS`] steps.
//! 4. *Atomic flip*: the routing table gets the target in place of the
//!    source and `epoch + 1`, the target starts serving and the source
//!    drops its replica. A client that still sends to the source gets
//!    `MOVED` with the new owner and epoch.
//!
//! Every step first checks that the partition's leader and the target can
//! be reached; if one cannot, the move is aborted (the target's copy is
//! dropped, writes are unfrozen) and the partition stays where it was.
//!
//! With `fenced: false` steps 3 and 4 are done the naive way: no freeze,
//! the routing table and the target are updated but the source is not told
//! (it would find out at its next periodic refresh), and followers do not
//! check epochs. A client with a stale routing table keeps writing to the
//! source, gets `200`, and the write is never seen again: the lost-write
//! bug that `regression_unfenced_flip_loses_acknowledged_writes` catches.
//!
//! Author: Animesh Kumar Dubey

use crate::rng::hash_str;
use std::collections::{BTreeMap, BTreeSet};
use std::ops::Bound;

/// A storage node id (shown as `n<id>`).
pub type NodeId = u32;
/// A partition id, `0..P`.
pub type PartitionId = u32;

/// Catch-up steps of one move after which the rest of the log is replayed in
/// one step, over the copy budget: a partition written faster than the
/// throttle copies would otherwise never finish moving, and its log would
/// grow without bound.
pub const MAX_CATCH_UP_STEPS: u32 = 64;
/// Finished migrations kept for [`Cluster::migrations`]; older ones are
/// forgotten ([`Stats`] keeps the totals).
pub const FINISHED_MIGRATIONS_KEPT: usize = 64;

/// `n<id>`.
pub fn node_name(n: NodeId) -> String {
    format!("n{n}")
}

/// A stored value.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Entry {
    /// The value.
    pub value: String,
    /// Cluster-wide increasing write version.
    pub version: u64,
    /// Bytes this entry counts for when it is copied (its real size, or a
    /// logical size given by the writer, so a simulation can model 16 KiB
    /// documents without storing them).
    pub size: u64,
}

/// What a replica is for its partition, as its node believes.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Role {
    /// Serves reads and writes.
    Leader,
    /// Receives every write from the leader.
    Follower,
    /// Being filled by a migration; serves nothing.
    Importing,
}

/// One partition's copy on one node.
#[derive(Debug, Clone)]
pub struct Replica {
    /// Role as this node believes it.
    pub role: Role,
    /// Epoch as this node believes it.
    pub epoch: u64,
    /// Writes refused (`TRY_AGAIN`) during the flip of a move.
    pub frozen: bool,
    /// The data.
    pub data: BTreeMap<String, Entry>,
    /// The leader's view of its followers.
    pub followers: Vec<NodeId>,
    /// Writes since a migration started copying from this leader that the
    /// target has not replayed yet.
    pub log: Option<Vec<(String, Entry)>>,
}

impl Replica {
    fn new(role: Role, epoch: u64) -> Self {
        Replica {
            role,
            epoch,
            frozen: false,
            data: BTreeMap::new(),
            followers: Vec::new(),
            log: None,
        }
    }

    /// Bytes stored (sum of entry sizes).
    pub fn bytes(&self) -> u64 {
        self.data.values().map(|e| e.size).sum()
    }
}

/// A storage node.
#[derive(Debug, Clone)]
pub struct NodeState {
    /// Process running (false after [`Cluster::kill`]).
    pub up: bool,
    /// Cut off from the placement driver (no heartbeats, no updates), but
    /// still reachable by clients and peers.
    pub isolated: bool,
    /// The placement driver has declared it dead.
    pub declared_dead: bool,
    /// Last heartbeat the placement driver received.
    pub last_heartbeat_ms: u64,
    /// The node serves as leader only before this time.
    pub lease_until_ms: u64,
    /// Being drained: still serving, but a planner moves every replica off.
    pub draining: bool,
    /// Replicas by partition.
    pub replicas: BTreeMap<PartitionId, Replica>,
}

/// One partition's entry in the routing table.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Route {
    /// Goes up on every change of owner or membership.
    pub epoch: u64,
    /// Replicas; the first is the leader. Empty if every copy is lost.
    pub replicas: Vec<NodeId>,
}

impl Route {
    /// The leader, if any replica is left.
    pub fn leader(&self) -> Option<NodeId> {
        self.replicas.first().copied()
    }
}

/// The placement driver's routing table.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RoutingTable {
    /// Goes up on every change.
    pub version: u64,
    /// One route per partition.
    pub routes: Vec<Route>,
}

/// Settings for [`Cluster::new`].
#[derive(Debug, Clone)]
pub struct ClusterConfig {
    /// Partitions (fixed for the life of the cluster).
    pub partitions: u32,
    /// Copies of each partition.
    pub replication: usize,
    /// Freeze, notify the source and check epochs when moving a partition.
    pub fenced: bool,
    /// Lease a heartbeat buys a node.
    pub lease_ms: u64,
    /// Silence after which the placement driver declares a node dead. Must
    /// be longer than the lease.
    pub failure_timeout_ms: u64,
}

impl Default for ClusterConfig {
    fn default() -> Self {
        ClusterConfig {
            partitions: 64,
            replication: 2,
            fenced: true,
            lease_ms: 2_000,
            failure_timeout_ms: 3_000,
        }
    }
}

impl ClusterConfig {
    /// Reject settings that break an invariant.
    pub fn validate(&self) -> Result<(), String> {
        if self.partitions == 0 || self.replication == 0 {
            return Err("partitions and replication must be at least 1".into());
        }
        if self.failure_timeout_ms <= self.lease_ms {
            return Err(format!(
                "failure_timeout_ms ({}) must exceed lease_ms ({}): otherwise a follower is promoted while the old leader still serves",
                self.failure_timeout_ms, self.lease_ms
            ));
        }
        Ok(())
    }
}

/// A request's operation.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Op {
    /// Read the key.
    Get,
    /// Write the key.
    Put {
        /// New value.
        value: String,
        /// Bytes it counts for (see [`Entry::size`]).
        size: u64,
    },
}

/// A node's answer.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Reply {
    /// A read: the entry, or none.
    Found(Option<Entry>),
    /// A write was applied on every replica.
    Written {
        /// Its version.
        version: u64,
    },
    /// This node does not lead the partition: go to `leader` (epoch `epoch`).
    Moved {
        /// The partition.
        partition: PartitionId,
        /// The current leader per the routing table.
        leader: Option<NodeId>,
        /// Its epoch.
        epoch: u64,
    },
    /// Retry shortly (the partition is frozen for a flip, or the node had
    /// to refresh its view first).
    TryAgain {
        /// The partition.
        partition: PartitionId,
        /// Why.
        reason: &'static str,
    },
    /// Cannot serve now (node down, lease expired, a replica down, fenced).
    Unavailable {
        /// Why.
        reason: String,
    },
}

/// Phase of a partition move.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Phase {
    /// Snapshot copy in key order.
    Copying,
    /// Replaying the migration log.
    CatchingUp,
    /// Writes frozen; waiting for the flip.
    Frozen,
    /// Flipped.
    Done,
    /// Given up (a node died); the target's copy was dropped.
    Aborted,
}

impl Phase {
    /// Lower-case name for logs and JSON.
    pub fn as_str(&self) -> &'static str {
        match self {
            Phase::Copying => "copying",
            Phase::CatchingUp => "catching_up",
            Phase::Frozen => "frozen",
            Phase::Done => "done",
            Phase::Aborted => "aborted",
        }
    }
}

/// One partition replica being moved (or added, when `from` is `None`).
#[derive(Debug, Clone)]
pub struct Migration {
    /// Id.
    pub id: u64,
    /// The partition.
    pub partition: PartitionId,
    /// The replica it replaces (`None`: add a replica).
    pub from: Option<NodeId>,
    /// The new replica.
    pub to: NodeId,
    /// Why (node added, node failed, hot spot, ...).
    pub reason: String,
    /// Where it is.
    pub phase: Phase,
    cursor: Option<String>,
    catch_up_steps: u32,
    /// Why it was given up, if it was.
    pub abort_reason: Option<String>,
    /// Bytes copied by the snapshot.
    pub bytes_copied: u64,
    /// Bytes replayed from the log.
    pub log_bytes: u64,
    /// Keys copied by the snapshot.
    pub keys_copied: u64,
    /// Log entries replayed.
    pub log_entries: u64,
    /// When it started.
    pub started_ms: u64,
    /// When writes were frozen.
    pub frozen_at_ms: Option<u64>,
    /// When it flipped or was aborted.
    pub finished_ms: Option<u64>,
}

/// Counters over the cluster's life.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Stats {
    /// Moves flipped.
    pub moves_done: u64,
    /// Moves aborted.
    pub moves_aborted: u64,
    /// Bytes copied by moves (snapshot plus log).
    pub bytes_moved: u64,
    /// Keys copied by snapshots.
    pub keys_moved: u64,
    /// Leadership transfers (no data copied).
    pub leader_transfers: u64,
    /// Followers promoted after a leader was declared dead.
    pub promotions: u64,
    /// Partitions left with no replica.
    pub partitions_lost: u64,
    /// `MOVED` answers.
    pub moved: u64,
    /// `TRY_AGAIN` answers.
    pub try_again: u64,
    /// `UNAVAILABLE` answers.
    pub unavailable: u64,
    /// Sum of write-freeze durations.
    pub freeze_ms_total: u64,
    /// Longest write freeze.
    pub freeze_ms_max: u64,
}

/// A step of a migration, for [`Cluster::advance`].
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Advance {
    /// Copied or replayed this many bytes; more to do.
    Progress(u64),
    /// The log is drained and writes are frozen: call [`Cluster::flip`]
    /// (after the placement driver's round trip).
    ReadyToFlip(u64),
    /// Nothing to do (the migration is not active).
    Idle,
}

/// The placement driver and the storage nodes.
#[derive(Debug, Clone)]
pub struct Cluster {
    cfg: ClusterConfig,
    now_ms: u64,
    nodes: BTreeMap<NodeId, NodeState>,
    table: RoutingTable,
    migrations: BTreeMap<u64, Migration>,
    next_migration: u64,
    next_version: u64,
    /// Counters.
    pub stats: Stats,
    /// When `Some`, a human-readable line per step (for worked examples).
    pub trace: Option<Vec<String>>,
}

impl Cluster {
    /// A cluster of `nodes` with partitions dealt round-robin: partition
    /// `p` has replicas `nodes[(p + i) mod n]` for `i < replication`.
    pub fn new(cfg: ClusterConfig, nodes: &[NodeId]) -> Result<Self, String> {
        cfg.validate()?;
        if nodes.len() < cfg.replication {
            return Err("fewer nodes than replicas".into());
        }
        let mut c = Cluster {
            nodes: BTreeMap::new(),
            table: RoutingTable {
                version: 1,
                routes: Vec::new(),
            },
            migrations: BTreeMap::new(),
            next_migration: 1,
            next_version: 0,
            now_ms: 0,
            stats: Stats::default(),
            trace: None,
            cfg,
        };
        for &n in nodes {
            c.add_node(n);
        }
        for p in 0..c.cfg.partitions {
            let replicas: Vec<NodeId> = (0..c.cfg.replication)
                .map(|i| nodes[(p as usize + i) % nodes.len()])
                .collect();
            c.table.routes.push(Route {
                epoch: 1,
                replicas: replicas.clone(),
            });
            for &n in &replicas {
                c.nodes
                    .get_mut(&n)
                    .unwrap()
                    .replicas
                    .insert(p, Replica::new(Role::Follower, 1));
            }
            c.sync_partition(p);
        }
        Ok(c)
    }

    fn log(&mut self, line: String) {
        if let Some(t) = &mut self.trace {
            t.push(format!("t={} ms {line}", self.now_ms));
        }
    }

    /// The configuration.
    pub fn config(&self) -> &ClusterConfig {
        &self.cfg
    }

    /// The placement driver's clock.
    pub fn now_ms(&self) -> u64 {
        self.now_ms
    }

    /// The routing table.
    pub fn table(&self) -> &RoutingTable {
        &self.table
    }

    /// Every node.
    pub fn nodes(&self) -> &BTreeMap<NodeId, NodeState> {
        &self.nodes
    }

    /// Every active migration and the last finished ones.
    pub fn migrations(&self) -> &BTreeMap<u64, Migration> {
        &self.migrations
    }

    /// Migrations not yet done or aborted.
    pub fn active_migrations(&self) -> Vec<u64> {
        self.migrations
            .values()
            .filter(|m| !matches!(m.phase, Phase::Done | Phase::Aborted))
            .map(|m| m.id)
            .collect()
    }

    /// Nodes that are up, not declared dead and not draining (the ones a
    /// planner may place replicas on).
    pub fn live_nodes(&self) -> Vec<NodeId> {
        self.nodes
            .iter()
            .filter(|(_, s)| s.up && !s.declared_dead && !s.draining)
            .map(|(&n, _)| n)
            .collect()
    }

    /// Whether `n` runs and the placement driver can reach it (it is not
    /// cut off and not declared dead).
    pub fn reachable(&self, n: NodeId) -> bool {
        self.nodes
            .get(&n)
            .is_some_and(|s| s.up && !s.isolated && !s.declared_dead)
    }

    /// Start draining node `n` (graceful removal): a planner moves its
    /// replicas away while it keeps serving them.
    pub fn drain(&mut self, n: NodeId) -> bool {
        let Some(s) = self.nodes.get_mut(&n) else {
            return false;
        };
        s.draining = true;
        self.log(format!("node {} draining", node_name(n)));
        true
    }

    /// The partition of a key: `hash(key) mod P`.
    pub fn partition_of(&self, key: &str) -> PartitionId {
        partition_of(key, self.cfg.partitions)
    }

    /// Move the clock forward without heartbeats or failure detection (a
    /// simulation calls [`Cluster::tick`] on its own period).
    pub fn set_now(&mut self, now_ms: u64) {
        self.now_ms = self.now_ms.max(now_ms);
    }

    /// Add an empty node (a planner then gives it partitions).
    pub fn add_node(&mut self, n: NodeId) {
        let now = self.now_ms;
        let lease = self.cfg.lease_ms;
        self.nodes.insert(
            n,
            NodeState {
                up: true,
                isolated: false,
                declared_dead: false,
                last_heartbeat_ms: now,
                lease_until_ms: now + lease,
                draining: false,
                replicas: BTreeMap::new(),
            },
        );
        self.log(format!("node {} joined", node_name(n)));
    }

    /// Crash a node: it stops answering and heartbeating.
    pub fn kill(&mut self, n: NodeId) {
        if let Some(s) = self.nodes.get_mut(&n) {
            s.up = false;
        }
        self.log(format!("node {} crashed", node_name(n)));
    }

    /// Cut a node off from the placement driver only (a network partition):
    /// clients and peers still reach it, but its lease is not renewed and it
    /// misses routing updates.
    pub fn isolate(&mut self, n: NodeId) {
        if let Some(s) = self.nodes.get_mut(&n) {
            s.isolated = true;
        }
        self.log(format!(
            "node {} cut off from the placement driver",
            node_name(n)
        ));
    }

    /// Reconnect an isolated node. If it was declared dead meanwhile its
    /// replicas are stale and dropped: it rejoins empty.
    pub fn heal(&mut self, n: NodeId) {
        let now = self.now_ms;
        let lease = self.cfg.lease_ms;
        if let Some(s) = self.nodes.get_mut(&n) {
            s.isolated = false;
            if !s.up {
                return; // the link is back, the process is not
            }
            s.last_heartbeat_ms = now;
            s.lease_until_ms = now + lease;
            if s.declared_dead {
                s.replicas.clear();
                s.declared_dead = false;
            }
        }
        let parts: Vec<PartitionId> = self
            .nodes
            .get(&n)
            .map(|s| s.replicas.keys().copied().collect())
            .unwrap_or_default();
        for p in parts {
            self.sync_node(n, p);
        }
        self.log(format!("node {} reconnected", node_name(n)));
    }

    /// Advance the clock: heartbeats from every reachable node renew their
    /// leases; nodes silent for longer than the failure timeout are declared
    /// dead (followers promoted, epochs bumped, migrations aborted).
    /// Returns the nodes declared dead now.
    pub fn tick(&mut self, now_ms: u64) -> Vec<NodeId> {
        self.now_ms = self.now_ms.max(now_ms);
        let now = self.now_ms;
        let (lease, timeout) = (self.cfg.lease_ms, self.cfg.failure_timeout_ms);
        let mut dead = Vec::new();
        for (&n, s) in self.nodes.iter_mut() {
            if s.up && !s.isolated {
                s.last_heartbeat_ms = now;
                s.lease_until_ms = now + lease;
            } else if !s.declared_dead && now.saturating_sub(s.last_heartbeat_ms) > timeout {
                dead.push(n);
            }
        }
        for &n in &dead {
            self.declare_dead(n);
        }
        dead
    }

    fn declare_dead(&mut self, n: NodeId) {
        self.nodes.get_mut(&n).unwrap().declared_dead = true;
        self.log(format!("placement driver: {} declared dead", node_name(n)));
        for id in self.active_migrations() {
            let m = &self.migrations[&id];
            let leader = self.table.routes[m.partition as usize].leader();
            if m.to == n || m.from == Some(n) || leader == Some(n) {
                self.abort(id, &format!("{} died", node_name(n)));
            }
        }
        for p in 0..self.cfg.partitions {
            let route = &mut self.table.routes[p as usize];
            let Some(pos) = route.replicas.iter().position(|&r| r == n) else {
                continue;
            };
            route.replicas.remove(pos);
            route.epoch += 1;
            let epoch = route.epoch;
            match (pos, route.replicas.first().copied()) {
                (_, None) => {
                    self.stats.partitions_lost += 1;
                    self.log(format!("partition {p}: no replica left"));
                }
                (0, Some(new_leader)) => {
                    self.stats.promotions += 1;
                    self.log(format!(
                        "partition {p}: follower {} promoted to leader, epoch {epoch}",
                        node_name(new_leader)
                    ));
                }
                _ => {}
            }
            self.sync_partition(p);
        }
        self.table.version += 1;
    }

    /// Bring every reachable replica of `p` in line with the routing table
    /// (the placement driver's notification after a change).
    fn sync_partition(&mut self, p: PartitionId) {
        let nodes: Vec<NodeId> = self
            .nodes
            .iter()
            .filter(|(_, s)| s.replicas.contains_key(&p))
            .map(|(&n, _)| n)
            .collect();
        for n in nodes {
            if !self.nodes[&n].isolated && !self.nodes[&n].declared_dead {
                self.sync_node(n, p);
            }
        }
    }

    /// One node learns the current route of `p` (a notification, or the
    /// node's own periodic refresh).
    pub fn sync_node(&mut self, n: NodeId, p: PartitionId) {
        let route = self.table.routes[p as usize].clone();
        let importing = self.migrations.values().any(|m| {
            m.partition == p && m.to == n && !matches!(m.phase, Phase::Done | Phase::Aborted)
        });
        let Some(s) = self.nodes.get_mut(&n) else {
            return;
        };
        match route.replicas.iter().position(|&r| r == n) {
            Some(pos) => {
                let r = s
                    .replicas
                    .entry(p)
                    .or_insert_with(|| Replica::new(Role::Follower, route.epoch));
                r.epoch = route.epoch;
                r.role = if pos == 0 {
                    Role::Leader
                } else {
                    Role::Follower
                };
                r.followers = if pos == 0 {
                    route.replicas[1..].to_vec()
                } else {
                    Vec::new()
                };
                if pos != 0 {
                    r.frozen = false;
                    r.log = None;
                }
            }
            None if importing => {}
            None => {
                s.replicas.remove(&p);
            }
        }
    }

    /// Every node refreshes its whole view from the routing table (what a
    /// node does periodically; the unfenced flip relies on it).
    pub fn refresh_all_nodes(&mut self) {
        let pairs: Vec<(NodeId, PartitionId)> = self
            .nodes
            .iter()
            .filter(|(_, s)| s.up && !s.isolated && !s.declared_dead)
            .flat_map(|(&n, s)| s.replicas.keys().map(move |&p| (n, p)))
            .collect();
        for (n, p) in pairs {
            self.sync_node(n, p);
        }
    }

    fn moved(&mut self, p: PartitionId) -> Reply {
        self.stats.moved += 1;
        let r = &self.table.routes[p as usize];
        Reply::Moved {
            partition: p,
            leader: r.leader(),
            epoch: r.epoch,
        }
    }

    fn unavailable(&mut self, reason: String) -> Reply {
        self.stats.unavailable += 1;
        Reply::Unavailable { reason }
    }

    /// A request for `key` arrives at node `n` from a client whose routing
    /// table says the partition is at epoch `client_epoch` (0 if unknown).
    pub fn handle(&mut self, n: NodeId, key: &str, client_epoch: u64, op: Op) -> Reply {
        let p = self.partition_of(key);
        let fenced = self.cfg.fenced;
        let now = self.now_ms;
        let Some(s) = self.nodes.get(&n) else {
            return self.unavailable(format!("unknown node {}", node_name(n)));
        };
        let (up, isolated, lease_until) = (s.up, s.isolated, s.lease_until_ms);
        let leader_view = match s.replicas.get(&p) {
            Some(r) if r.role == Role::Leader => Some((r.epoch, r.frozen, r.followers.clone())),
            _ => None,
        };
        if !up {
            return self.unavailable(format!("{} is down", node_name(n)));
        }
        let Some((epoch, frozen, followers)) = leader_view else {
            return self.moved(p);
        };
        if now > lease_until {
            return self.unavailable(format!("{} lease expired", node_name(n)));
        }
        if fenced && client_epoch > epoch {
            // The client has heard of a newer epoch than this node: the node
            // is behind. It refreshes before answering anything.
            if !isolated {
                self.sync_node(n, p);
            }
            self.stats.try_again += 1;
            return Reply::TryAgain {
                partition: p,
                reason: "node refreshed its routing",
            };
        }
        let (value, size) = match op {
            Op::Get => {
                let e = self.nodes[&n].replicas[&p].data.get(key).cloned();
                return Reply::Found(e);
            }
            Op::Put { value, size } => (value, size),
        };
        if frozen {
            self.stats.try_again += 1;
            return Reply::TryAgain {
                partition: p,
                reason: "partition frozen for a move",
            };
        }
        // Check every follower before applying anything.
        for &f in &followers {
            let fs = &self.nodes[&f];
            if !fs.up {
                return self.unavailable(format!("replica {} is down", node_name(f)));
            }
            match fs.replicas.get(&p) {
                Some(fr) if fenced && fr.epoch > epoch => {
                    return self.unavailable(format!(
                        "fenced: {} is at epoch {}, leader {} at {}",
                        node_name(f),
                        fr.epoch,
                        node_name(n),
                        epoch
                    ));
                }
                Some(_) => {}
                None => return self.unavailable(format!("replica {} has no copy", node_name(f))),
            }
        }
        self.next_version += 1;
        let entry = Entry {
            value,
            version: self.next_version,
            size,
        };
        for &f in &followers {
            let fr = self
                .nodes
                .get_mut(&f)
                .unwrap()
                .replicas
                .get_mut(&p)
                .unwrap();
            fr.data.insert(key.to_string(), entry.clone());
        }
        let r = self
            .nodes
            .get_mut(&n)
            .unwrap()
            .replicas
            .get_mut(&p)
            .unwrap();
        if let Some(log) = &mut r.log {
            log.push((key.to_string(), entry.clone()));
        }
        r.data.insert(key.to_string(), entry);
        Reply::Written {
            version: self.next_version,
        }
    }

    /// Read `key` from the leader the routing table names (no lease or
    /// epoch checks): what the store holds, for checking acknowledged
    /// writes after a run.
    pub fn read_authoritative(&self, key: &str) -> Option<Entry> {
        let p = self.partition_of(key);
        let leader = self.table.routes[p as usize].leader()?;
        self.nodes[&leader].replicas.get(&p)?.data.get(key).cloned()
    }

    /// `(replicas, leaders)` the routing table gives each node, for every
    /// node: also one that is draining or has crashed and still holds some.
    pub fn table_counts(&self) -> BTreeMap<NodeId, (usize, usize)> {
        let mut c: BTreeMap<NodeId, (usize, usize)> =
            self.nodes.keys().map(|&n| (n, (0, 0))).collect();
        for r in &self.table.routes {
            for (i, n) in r.replicas.iter().enumerate() {
                let v = c.entry(*n).or_default();
                v.0 += 1;
                v.1 += usize::from(i == 0);
            }
        }
        c
    }

    /// Replicas per live node (a draining node is not one: see
    /// [`Cluster::table_counts`]).
    pub fn replica_counts(&self) -> BTreeMap<NodeId, usize> {
        let mut c: BTreeMap<NodeId, usize> =
            self.live_nodes().into_iter().map(|n| (n, 0)).collect();
        for r in &self.table.routes {
            for n in &r.replicas {
                if let Some(v) = c.get_mut(n) {
                    *v += 1;
                }
            }
        }
        c
    }

    /// Leaders per live node.
    pub fn leader_counts(&self) -> BTreeMap<NodeId, usize> {
        let mut c: BTreeMap<NodeId, usize> =
            self.live_nodes().into_iter().map(|n| (n, 0)).collect();
        for r in &self.table.routes {
            if let Some(v) = r.leader().and_then(|l| c.get_mut(&l)) {
                *v += 1;
            }
        }
        c
    }

    /// Keys and bytes per node (every replica it holds), by node.
    pub fn node_usage(&self) -> BTreeMap<NodeId, (u64, u64)> {
        self.nodes
            .iter()
            .map(|(&n, s)| {
                let keys = s.replicas.values().map(|r| r.data.len() as u64).sum();
                let bytes = s.replicas.values().map(|r| r.bytes()).sum();
                (n, (keys, bytes))
            })
            .collect()
    }

    /// Start moving partition `p`'s replica from `from` (or adding one,
    /// when `from` is `None`) to `to`. The leader starts logging writes.
    pub fn start_migration(
        &mut self,
        p: PartitionId,
        from: Option<NodeId>,
        to: NodeId,
        reason: &str,
    ) -> Result<u64, String> {
        let route = self
            .table
            .routes
            .get(p as usize)
            .ok_or("no such partition")?
            .clone();
        let target = self.nodes.get(&to).ok_or("no such target node")?;
        if !self.reachable(to) {
            return Err(format!("{} is not live", node_name(to)));
        }
        if route.replicas.contains(&to) || target.replicas.contains_key(&p) {
            return Err(format!("{} already holds partition {p}", node_name(to)));
        }
        if let Some(f) = from {
            if !route.replicas.contains(&f) {
                return Err(format!("{} does not hold partition {p}", node_name(f)));
            }
        }
        if self
            .migrations
            .values()
            .any(|m| m.partition == p && !matches!(m.phase, Phase::Done | Phase::Aborted))
        {
            return Err(format!("partition {p} is already moving"));
        }
        let leader = route.leader().ok_or("partition has no replica")?;
        if !self.reachable(leader) {
            return Err(format!("leader {} is down", node_name(leader)));
        }
        self.nodes
            .get_mut(&leader)
            .unwrap()
            .replicas
            .get_mut(&p)
            .ok_or("leader has no replica")?
            .log = Some(Vec::new());
        self.nodes
            .get_mut(&to)
            .unwrap()
            .replicas
            .insert(p, Replica::new(Role::Importing, route.epoch));
        self.forget_old_migrations();
        let id = self.next_migration;
        self.next_migration += 1;
        self.migrations.insert(
            id,
            Migration {
                id,
                partition: p,
                from,
                to,
                reason: reason.to_string(),
                phase: Phase::Copying,
                cursor: None,
                catch_up_steps: 0,
                abort_reason: None,
                bytes_copied: 0,
                log_bytes: 0,
                keys_copied: 0,
                log_entries: 0,
                started_ms: self.now_ms,
                frozen_at_ms: None,
                finished_ms: None,
            },
        );
        let what = match from {
            Some(f) => format!("move partition {p} {} -> {}", node_name(f), node_name(to)),
            None => format!("add a replica of partition {p} on {}", node_name(to)),
        };
        self.log(format!(
            "migration {id}: {what} ({reason}); leader {} starts a migration log",
            node_name(leader)
        ));
        Ok(id)
    }

    /// Whether a move of `p` to `to` has to wait before it can start: an end
    /// is out of reach and not yet declared dead (it comes back, or the next
    /// plan leaves it out), or the target still holds a copy it has not
    /// been told to drop.
    pub fn must_wait(&self, p: PartitionId, to: NodeId) -> bool {
        let route = &self.table.routes[p as usize];
        let away = |n: NodeId| !self.reachable(n);
        route.leader().is_some_and(away)
            || away(to)
            || (!route.replicas.contains(&to) && self.nodes[&to].replicas.contains_key(&p))
    }

    fn forget_old_migrations(&mut self) {
        let finished: Vec<u64> = self
            .migrations
            .values()
            .filter(|m| matches!(m.phase, Phase::Done | Phase::Aborted))
            .map(|m| m.id)
            .collect();
        let drop = finished.len().saturating_sub(FINISHED_MIGRATIONS_KEPT);
        for id in &finished[..drop] {
            self.migrations.remove(id);
        }
    }

    /// The end of migration `id` that cannot be reached (the partition's
    /// leader, which is the copy's source, or the target), if any.
    fn lost_end(&self, id: u64) -> Option<NodeId> {
        let m = self.migrations.get(&id)?;
        [self.leader_of_migration(id)?, m.to]
            .into_iter()
            .find(|&n| !self.reachable(n))
    }

    fn leader_of_migration(&self, id: u64) -> Option<NodeId> {
        let m = self.migrations.get(&id)?;
        self.table.routes[m.partition as usize].leader()
    }

    /// Do up to `max_bytes` of migration `id`'s work: copy the next chunk of
    /// the snapshot, or replay the next part of the log. When the log is
    /// drained, freeze writes (fenced) and report [`Advance::ReadyToFlip`].
    /// A move whose leader or target cannot be reached is aborted.
    pub fn advance(&mut self, id: u64, max_bytes: u64) -> Advance {
        let Some(m) = self.migrations.get(&id).cloned() else {
            return Advance::Idle;
        };
        let Some(leader) = self.leader_of_migration(id) else {
            return Advance::Idle;
        };
        if !matches!(m.phase, Phase::Done | Phase::Aborted) {
            if let Some(n) = self.lost_end(id) {
                self.abort(id, &format!("{} cannot be reached", node_name(n)));
                return Advance::Idle;
            }
        }
        let p = m.partition;
        match m.phase {
            Phase::Copying => {
                let src = &self.nodes[&leader].replicas[&p].data;
                let lower = match &m.cursor {
                    Some(c) => Bound::Excluded(c.clone()),
                    None => Bound::Unbounded,
                };
                let mut chunk = Vec::new();
                let mut bytes = 0;
                for (k, e) in src.range::<String, _>((lower, Bound::Unbounded)) {
                    if bytes >= max_bytes && !chunk.is_empty() {
                        break;
                    }
                    bytes += e.size;
                    chunk.push((k.clone(), e.clone()));
                }
                let done = chunk.is_empty()
                    || src
                        .range::<String, _>((
                            Bound::Excluded(chunk.last().unwrap().0.clone()),
                            Bound::Unbounded,
                        ))
                        .next()
                        .is_none();
                let n = chunk.len() as u64;
                let last = chunk.last().map(|(k, _)| k.clone());
                let tgt = self
                    .nodes
                    .get_mut(&m.to)
                    .unwrap()
                    .replicas
                    .get_mut(&p)
                    .unwrap();
                for (k, e) in chunk {
                    apply_newer(&mut tgt.data, k, e);
                }
                let mm = self.migrations.get_mut(&id).unwrap();
                mm.bytes_copied += bytes;
                mm.keys_copied += n;
                if last.is_some() {
                    mm.cursor = last;
                }
                if done {
                    mm.phase = Phase::CatchingUp;
                    let line = format!(
                        "migration {id}: snapshot copied ({} keys, {} bytes); catching up from the log",
                        mm.keys_copied, mm.bytes_copied
                    );
                    self.log(line);
                }
                Advance::Progress(bytes)
            }
            Phase::CatchingUp => {
                let limit = if m.catch_up_steps < MAX_CATCH_UP_STEPS {
                    max_bytes
                } else {
                    u64::MAX
                };
                self.migrations.get_mut(&id).unwrap().catch_up_steps += 1;
                let (bytes, left) = self.replay_log(id, leader, limit);
                if left == 0 {
                    let fenced = self.cfg.fenced;
                    let now = self.now_ms;
                    if fenced {
                        self.nodes
                            .get_mut(&leader)
                            .unwrap()
                            .replicas
                            .get_mut(&p)
                            .unwrap()
                            .frozen = true;
                    }
                    let mm = self.migrations.get_mut(&id).unwrap();
                    mm.phase = Phase::Frozen;
                    mm.frozen_at_ms = Some(now);
                    let line = if fenced {
                        format!("migration {id}: log drained; leader {} freezes writes to partition {p}", node_name(leader))
                    } else {
                        format!("migration {id}: log drained; NO freeze (unfenced)")
                    };
                    self.log(line);
                    return Advance::ReadyToFlip(bytes);
                }
                Advance::Progress(bytes)
            }
            Phase::Frozen => Advance::ReadyToFlip(0),
            Phase::Done | Phase::Aborted => Advance::Idle,
        }
    }

    /// Replay up to `max_bytes` of the leader's migration log onto the
    /// target. Returns (bytes replayed, entries still to replay).
    fn replay_log(&mut self, id: u64, leader: NodeId, max_bytes: u64) -> (u64, usize) {
        let (p, to) = (self.migrations[&id].partition, self.migrations[&id].to);
        let mut bytes = 0;
        let Some(log) = self
            .nodes
            .get_mut(&leader)
            .and_then(|s| s.replicas.get_mut(&p))
            .and_then(|r| r.log.as_mut())
        else {
            return (0, 0);
        };
        let mut n = 0;
        while n < log.len() && (bytes < max_bytes || n == 0) {
            bytes += log[n].1.size;
            n += 1;
        }
        // Replayed entries leave the log, so it holds only what is missing.
        let part: Vec<(String, Entry)> = log.drain(..n).collect();
        let left = log.len();
        let tgt = self
            .nodes
            .get_mut(&to)
            .unwrap()
            .replicas
            .get_mut(&p)
            .unwrap();
        for (k, e) in part {
            apply_newer(&mut tgt.data, k, e);
        }
        let mm = self.migrations.get_mut(&id).unwrap();
        mm.log_entries += n as u64;
        mm.log_bytes += bytes;
        (bytes, left)
    }

    /// The flip: in one step give the partition its new replica list and
    /// `epoch + 1`, make the target serve and drop the source's replica.
    /// Fenced: writes are frozen, so the log is empty, and every replica and
    /// the source are told. Unfenced: writes that came after the log was
    /// drained are replayed first, and the source is not told (the bug).
    /// If the leader or the target cannot be reached, the move is aborted.
    pub fn flip(&mut self, id: u64) -> Result<(), String> {
        let m = self
            .migrations
            .get(&id)
            .cloned()
            .ok_or("no such migration")?;
        if m.phase != Phase::Frozen {
            return Err(format!(
                "migration {id} is {}, not frozen",
                m.phase.as_str()
            ));
        }
        let leader = self
            .leader_of_migration(id)
            .ok_or("partition has no leader")?;
        if let Some(n) = self.lost_end(id) {
            let why = format!("{} cannot be reached", node_name(n));
            self.abort(id, &why);
            return Err(why);
        }
        let p = m.partition;
        self.replay_log(id, leader, u64::MAX);
        let route = &mut self.table.routes[p as usize];
        match m.from {
            Some(f) => {
                let pos = route
                    .replicas
                    .iter()
                    .position(|&r| r == f)
                    .ok_or("source left the partition")?;
                route.replicas[pos] = m.to;
            }
            None => route.replicas.push(m.to),
        }
        route.epoch += 1;
        let epoch = route.epoch;
        let new_leader = route.replicas[0];
        self.table.version += 1;
        // Stop logging; unfreeze (the leader may stay leader for a follower move).
        if let Some(r) = self
            .nodes
            .get_mut(&leader)
            .and_then(|s| s.replicas.get_mut(&p))
        {
            r.log = None;
            r.frozen = false;
        }
        if self.cfg.fenced {
            self.sync_partition(p);
            if let Some(f) = m.from {
                if let Some(s) = self.nodes.get_mut(&f) {
                    s.replicas.remove(&p);
                }
            }
        } else {
            // Only the target and the replicas that stay are told; the
            // source keeps believing it leads the partition.
            let tell: Vec<NodeId> = self.table.routes[p as usize].replicas.clone();
            for n in tell {
                self.sync_node(n, p);
            }
        }
        let now = self.now_ms;
        // Unfenced, nothing was frozen (that is the bug).
        let freeze = if self.cfg.fenced {
            now - m.frozen_at_ms.unwrap_or(now)
        } else {
            0
        };
        self.stats.moves_done += 1;
        self.stats.bytes_moved += m.bytes_copied + m.log_bytes;
        self.stats.keys_moved += m.keys_copied;
        self.stats.freeze_ms_total += freeze;
        self.stats.freeze_ms_max = self.stats.freeze_ms_max.max(freeze);
        let mm = self.migrations.get_mut(&id).unwrap();
        mm.phase = Phase::Done;
        mm.finished_ms = Some(now);
        let replayed = mm.log_entries;
        self.log(format!(
            "migration {id}: flip: partition {p} -> replicas [{}], leader {}, epoch {epoch} (log entries replayed: {replayed}, writes frozen {freeze} ms)",
            self.table.routes[p as usize].replicas.iter().map(|&n| node_name(n)).collect::<Vec<_>>().join(", "),
            node_name(new_leader)
        ));
        Ok(())
    }

    /// Give up on migration `id`: drop the target's copy, stop the log,
    /// unfreeze.
    pub fn abort(&mut self, id: u64, why: &str) {
        let Some(m) = self.migrations.get(&id).cloned() else {
            return;
        };
        if matches!(m.phase, Phase::Done | Phase::Aborted) {
            return;
        }
        let p = m.partition;
        if let Some(s) = self.nodes.get_mut(&m.to) {
            if s.replicas
                .get(&p)
                .is_some_and(|r| r.role == Role::Importing)
            {
                s.replicas.remove(&p);
            }
        }
        for s in self.nodes.values_mut() {
            if let Some(r) = s.replicas.get_mut(&p) {
                r.log = None;
                r.frozen = false;
            }
        }
        let mm = self.migrations.get_mut(&id).unwrap();
        mm.phase = Phase::Aborted;
        mm.abort_reason = Some(why.to_string());
        mm.finished_ms = Some(self.now_ms);
        self.stats.moves_aborted += 1;
        self.log(format!("migration {id}: aborted ({why})"));
    }

    /// Make follower `to` the leader of `p` (no data copied: it has every
    /// acknowledged write already). Epoch + 1; every replica is told, so
    /// both the old and the new leader must be reachable.
    pub fn transfer_leader(&mut self, p: PartitionId, to: NodeId) -> Result<(), String> {
        if self
            .migrations
            .values()
            .any(|m| m.partition == p && !matches!(m.phase, Phase::Done | Phase::Aborted))
        {
            return Err(format!("partition {p} is moving"));
        }
        let route = &self.table.routes[p as usize];
        let pos = route
            .replicas
            .iter()
            .position(|&r| r == to)
            .ok_or_else(|| format!("{} is not a replica of partition {p}", node_name(to)))?;
        if pos == 0 {
            return Ok(());
        }
        let old = route.replicas[0];
        if let Some(n) = [to, old].into_iter().find(|&n| !self.reachable(n)) {
            return Err(format!("{} is not live", node_name(n)));
        }
        let route = &mut self.table.routes[p as usize];
        route.replicas.swap(0, pos);
        route.epoch += 1;
        self.table.version += 1;
        self.stats.leader_transfers += 1;
        let epoch = route.epoch;
        self.sync_partition(p);
        self.log(format!(
            "partition {p}: leadership to {}, epoch {epoch}",
            node_name(to)
        ));
        Ok(())
    }
}

/// `hash(key) mod partitions`.
pub fn partition_of(key: &str, partitions: u32) -> PartitionId {
    (hash_str(key) % partitions as u64) as PartitionId
}

/// Insert unless the stored entry is at least as new (replay is idempotent
/// and never undoes a newer write).
fn apply_newer(data: &mut BTreeMap<String, Entry>, k: String, e: Entry) {
    match data.get(&k) {
        Some(cur) if cur.version >= e.version => {}
        _ => {
            data.insert(k, e);
        }
    }
}

/// Which partitions each node holds, as the set of `(node, partition)`
/// pairs in the routing table (for comparing two tables).
pub fn placements(t: &RoutingTable) -> BTreeSet<(NodeId, PartitionId)> {
    t.routes
        .iter()
        .enumerate()
        .flat_map(|(p, r)| r.replicas.iter().map(move |&n| (n, p as PartitionId)))
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn put(c: &mut Cluster, key: &str, v: &str) -> Reply {
        let p = c.partition_of(key);
        let r = c.table().routes[p as usize].clone();
        c.handle(
            r.leader().unwrap(),
            key,
            r.epoch,
            Op::Put {
                value: v.into(),
                size: 10,
            },
        )
    }

    fn cluster(fenced: bool) -> Cluster {
        let cfg = ClusterConfig {
            partitions: 8,
            fenced,
            ..ClusterConfig::default()
        };
        Cluster::new(cfg, &[1, 2, 3, 4]).unwrap()
    }

    #[test]
    fn writes_reach_every_replica_and_reads_see_them() {
        let mut c = cluster(true);
        for i in 0..100 {
            assert!(matches!(
                put(&mut c, &format!("k{i}"), "v"),
                Reply::Written { .. }
            ));
        }
        for p in 0..8u32 {
            let r = &c.table().routes[p as usize];
            assert_eq!(r.replicas.len(), 2);
            let a = &c.nodes()[&r.replicas[0]].replicas[&p].data;
            let b = &c.nodes()[&r.replicas[1]].replicas[&p].data;
            assert_eq!(a, b);
        }
        assert_eq!(c.read_authoritative("k7").unwrap().value, "v");
    }

    #[test]
    fn a_non_leader_answers_moved_with_the_leader() {
        let mut c = cluster(true);
        let p = c.partition_of("x");
        let r = c.table().routes[p as usize].clone();
        let other = (1..=4).find(|n| !r.replicas.contains(n)).unwrap();
        assert_eq!(
            c.handle(other, "x", 0, Op::Get),
            Reply::Moved {
                partition: p,
                leader: r.leader(),
                epoch: r.epoch
            }
        );
    }

    #[test]
    fn a_move_copies_catches_up_freezes_and_flips() {
        let mut c = cluster(true);
        for i in 0..200 {
            put(&mut c, &format!("k{i}"), "a");
        }
        let p = c.partition_of("k1");
        let old = c.table().routes[p as usize].clone();
        let to = (1..=4).find(|n| !old.replicas.contains(n)).unwrap();
        let id = c.start_migration(p, old.leader(), to, "test").unwrap();
        assert!(matches!(c.advance(id, 30), Advance::Progress(_)));
        // A write during the copy goes into the log.
        put(&mut c, "k1", "b");
        while matches!(c.advance(id, 30), Advance::Progress(_)) {}
        // Frozen: writes refused, reads served.
        assert!(matches!(put(&mut c, "k1", "c"), Reply::TryAgain { .. }));
        assert!(matches!(
            c.handle(old.leader().unwrap(), "k1", old.epoch, Op::Get),
            Reply::Found(Some(_))
        ));
        c.flip(id).unwrap();
        let new = c.table().routes[p as usize].clone();
        assert_eq!(new.epoch, old.epoch + 1);
        assert_eq!(new.leader(), Some(to));
        assert_eq!(c.read_authoritative("k1").unwrap().value, "b");
        // The old leader now redirects.
        assert!(matches!(
            c.handle(old.leader().unwrap(), "k1", old.epoch, Op::Get),
            Reply::Moved { leader: Some(l), .. } if l == to
        ));
        assert!(!c.nodes()[&old.leader().unwrap()].replicas.contains_key(&p));
        assert_eq!(c.stats.moves_done, 1);
    }

    #[test]
    fn unfenced_flip_lets_the_old_leader_ack_writes_that_vanish() {
        let mut c = cluster(false);
        put(&mut c, "k1", "a");
        let p = c.partition_of("k1");
        let old = c.table().routes[p as usize].clone();
        let to = (1..=4).find(|n| !old.replicas.contains(n)).unwrap();
        let id = c.start_migration(p, old.leader(), to, "test").unwrap();
        while matches!(c.advance(id, 1_000), Advance::Progress(_)) {}
        c.flip(id).unwrap();
        // A client with the old table writes to the old leader: acknowledged...
        let r = c.handle(
            old.leader().unwrap(),
            "k1",
            old.epoch,
            Op::Put {
                value: "lost".into(),
                size: 4,
            },
        );
        assert!(matches!(r, Reply::Written { .. }));
        // ...but the partition's leader never sees it.
        assert_eq!(c.read_authoritative("k1").unwrap().value, "a");
    }

    #[test]
    fn a_dead_leader_is_replaced_after_its_lease_expires() {
        let mut c = cluster(true);
        put(&mut c, "k1", "a");
        let p = c.partition_of("k1");
        let old = c.table().routes[p as usize].clone();
        c.isolate(old.leader().unwrap());
        assert!(c.tick(2_500).is_empty()); // lease expired, not yet declared dead
        assert!(matches!(
            c.handle(old.leader().unwrap(), "k1", old.epoch, Op::Get),
            Reply::Unavailable { .. }
        ));
        assert_eq!(c.tick(3_100), vec![old.leader().unwrap()]);
        let new = c.table().routes[p as usize].clone();
        assert_eq!(new.leader(), Some(old.replicas[1]));
        assert!(new.epoch > old.epoch);
        assert_eq!(c.read_authoritative("k1").unwrap().value, "a");
        assert!(c.stats.promotions > 0);
        // The partition lost a replica and is now under-replicated.
        assert_eq!(new.replicas.len(), 1);
    }

    #[test]
    fn config_rejects_a_failure_timeout_shorter_than_the_lease() {
        let cfg = ClusterConfig {
            lease_ms: 3_000,
            failure_timeout_ms: 2_000,
            ..ClusterConfig::default()
        };
        assert!(Cluster::new(cfg, &[1, 2]).is_err());
    }

    #[test]
    fn leadership_transfer_bumps_the_epoch() {
        let mut c = cluster(true);
        let r = c.table().routes[0].clone();
        c.transfer_leader(0, r.replicas[1]).unwrap();
        let n = c.table().routes[0].clone();
        assert_eq!(n.leader(), Some(r.replicas[1]));
        assert_eq!(n.epoch, r.epoch + 1);
        assert!(c.transfer_leader(0, 99).is_err());
    }
}
