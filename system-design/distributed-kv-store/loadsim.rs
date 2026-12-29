//! Load tests: a deterministic cluster simulation on a virtual clock, a
//! storage-engine benchmark, and a short real HTTP run.
//!
//! **The cluster simulation** ([`simulate`]) drives the real code: a
//! [`Cluster`] of five nodes with their LSM engines, the real write path
//! ([`Cluster::prepare_write`] and [`Cluster::deliver`]), the real read
//! repair and anti-entropy, and a [`PhiAccrual`] failure detector fed by
//! heartbeats. Virtual time is in microseconds and moves from event to
//! event (a binary heap):
//!
//! * requests arrive at a steady rate, 80% reads, keys drawn from a Zipf
//!   distribution (a few hot keys, a long tail);
//! * every message takes a modelled network delay (a base, jitter, a 1%
//!   chance of a 5 to 15 ms spike, and one slower node), and every replica
//!   serves operations one at a time, in the order they arrive;
//! * a write goes from the client to a coordinating replica, which stores
//!   its own copy and sends the others; each copy is applied when its
//!   replica has served it, so a replica that has not received it yet still
//!   answers with the old version (the source of stale reads when
//!   `R + W <= N`). The write succeeds when the news of its W-th
//!   acknowledgement is back at the client;
//! * a read is coordinated by the client library itself, which asks every
//!   replica it believes to be up (the Dynamo paper's client-driven
//!   coordination). It succeeds at its R-th reply, from those replies. So a
//!   read has no hop through a coordinator, and a write has: do not compare
//!   the two latencies with each other, only between settings;
//! * one node crashes (memtable lost, WAL replayed on restart). Until the
//!   detector suspects it, copies sent to it are lost and requests that
//!   need it time out; once suspected, writes go to a stand-in as hints;
//!   when it is back and trusted again, the hints are handed off;
//! * a timed-out request is retried once after a jittered backoff, on
//!   another coordinator for writes.
//!
//! At the end the simulation counts the keys whose replicas still
//! disagree, runs one anti-entropy sweep and checks that every key
//! converged. A read is **stale** when it started after some write to its
//! key was acknowledged and returned no version that descends that write.
//!
//! **The storage benchmark** ([`storage_bench`]) runs one engine with
//! size-tiered compaction, size-tiered without Bloom filters, and leveled
//! compaction on the same workload and measures write, read and space
//! amplification.
//!
//! Everything above is integer arithmetic on seeded generators, so the
//! numbers are the same on every machine and are checked against
//! `tests/regression/golden/load_test.json`.
//!
//! **The HTTP run** ([`http_run`]) starts the real `KvService` on
//! 127.0.0.1:0 and has client threads write and read their own keys. Its
//! timings depend on the machine, so only correctness is checked.
//!
//! Author: Animesh Kumar Dubey

use crate::cluster::{Cluster, Config, Consistency, Target};
use crate::engine::{Compaction, Engine, EngineConfig};
use crate::failure::{Detector, PhiAccrual};
use crate::http::{send, Server};
use crate::metrics::Histogram;
use crate::node::{reconcile, Versioned};
use crate::rng::{SplitMix64, Zipf};
use crate::server::KvService;
use crate::vclock::VClock;
use std::cmp::Reverse;
use std::collections::{BTreeMap, BinaryHeap, HashMap};
use std::io;
use std::sync::{Arc, Mutex};
use std::time::Instant;

/// The five nodes of every simulation.
pub const NODES: [&str; 5] = ["a", "b", "c", "d", "e"];

/// The demand.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Workload {
    /// Simulated milliseconds.
    pub duration_ms: u64,
    /// Requests per simulated second.
    pub ops_per_s: u64,
    /// Percent of requests that are reads.
    pub read_pct: u64,
    /// Distinct keys (Zipf-distributed).
    pub keys: usize,
    /// Seed for arrivals, keys and network delays.
    pub seed: u64,
}

/// The network and the replicas' speed.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Network {
    /// One-way delay floor, us.
    pub base_us: u64,
    /// Uniform jitter added to it, us.
    pub jitter_us: u64,
    /// Chance of a delay spike, per mille.
    pub spike_per_mille: u64,
    /// Spike size: 1 to 3 times this, us.
    pub spike_us: u64,
    /// A node whose messages take longer (a noisy neighbour).
    pub slow_node: String,
    /// Its extra one-way delay, us.
    pub slow_extra_us: u64,
    /// Time a replica spends on a read, us.
    pub read_service_us: u64,
    /// Time a replica spends on a write, us.
    pub write_service_us: u64,
}

/// A node crash and restart.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Outage {
    /// The node.
    pub node: String,
    /// When it crashes, ms.
    pub crash_ms: u64,
    /// When it restarts, ms.
    pub recover_ms: u64,
}

/// One simulated configuration.
#[derive(Debug, Clone)]
pub struct SimConfig {
    /// Name for the table.
    pub name: String,
    /// Consistency level of every read.
    pub read: Consistency,
    /// Consistency level of every write.
    pub write: Consistency,
    /// The demand.
    pub workload: Workload,
    /// Delays and service times.
    pub network: Network,
    /// The injected crash.
    pub outage: Option<Outage>,
    /// Client timeout per attempt, ms.
    pub timeout_ms: u64,
    /// Retries after a timeout.
    pub retries: u32,
    /// Heartbeat period, ms.
    pub heartbeat_ms: u64,
    /// Phi threshold for suspicion.
    pub phi_threshold: f64,
    /// Every node's storage engine.
    pub storage: EngineConfig,
}

/// What one configuration did.
#[derive(Debug, Clone, PartialEq)]
pub struct SimReport {
    /// Configuration name.
    pub name: String,
    /// R.
    pub r: usize,
    /// W.
    pub w: usize,
    /// Requests that arrived.
    pub requests: u64,
    /// Reads that arrived.
    pub reads: u64,
    /// Writes that arrived.
    pub writes: u64,
    /// Reads answered.
    pub ok_reads: u64,
    /// Writes acknowledged.
    pub ok_writes: u64,
    /// Requests that failed after their retry (timeouts and unavailable).
    pub failed: u64,
    /// Of those, refused at once because too few replicas were believed up.
    pub unavailable: u64,
    /// Second attempts.
    pub retries: u64,
    /// Answered requests per simulated second.
    pub ok_per_s: u64,
    /// Reads that missed an acknowledged write.
    pub stale_reads: u64,
    /// Read latency, us.
    pub read_p50_us: u64,
    /// p95, us.
    pub read_p95_us: u64,
    /// p99, us.
    pub read_p99_us: u64,
    /// Write latency, us.
    pub write_p50_us: u64,
    /// p95, us.
    pub write_p95_us: u64,
    /// p99, us.
    pub write_p99_us: u64,
    /// Write copies sent to the crashed node before it was suspected (lost).
    pub lost_copies: u64,
    /// Write copies kept as hints.
    pub hints_stored: u64,
    /// Hints handed off after the node came back.
    pub hints_delivered: u64,
    /// Crash to suspicion, ms.
    pub detection_ms: u64,
    /// Restart to being trusted again, ms.
    pub rejoin_ms: u64,
    /// Times a live node was suspected.
    pub false_suspicions: u64,
    /// WAL records the crashed node replayed on restart.
    pub wal_replayed: u64,
    /// Replica operations (reads, writes, hints) per simulated second.
    pub replica_ops_per_s: u64,
    /// The busiest node's share of replica operations, percent.
    pub busiest_node_pct: u64,
    /// Read repairs.
    pub read_repairs: u64,
    /// Keys whose replicas disagreed at the end, before anti-entropy.
    pub divergent_keys: u64,
    /// Keys repaired by the final anti-entropy sweep.
    pub anti_entropy_repaired: u64,
    /// Whether every key's replicas agreed after the sweep.
    pub converged: bool,
    /// Mean storage-engine write amplification over the nodes, x100.
    pub write_amp_x100: u64,
}

impl SimReport {
    /// Failed requests as a share of all requests.
    pub fn error_rate(&self) -> f64 {
        ratio(self.failed, self.requests)
    }

    /// Stale reads as a share of answered reads.
    pub fn stale_rate(&self) -> f64 {
        ratio(self.stale_reads, self.ok_reads)
    }
}

fn ratio(a: u64, b: u64) -> f64 {
    if b == 0 {
        0.0
    } else {
        a as f64 / b as f64
    }
}

/// The workload every standard configuration gets: 10 s of 1,000 requests
/// per second, 80% reads, 1,000 Zipf keys.
pub fn standard_workload() -> Workload {
    Workload {
        duration_ms: 10_000,
        ops_per_s: 1_000,
        read_pct: 80,
        keys: 1_000,
        seed: 2026,
    }
}

/// The network of every standard configuration: 200 to 500 us one way, a
/// 1% chance of a 5 to 15 ms spike, node e 1.5 ms slower, 100 us per
/// replica read and 150 us per replica write.
pub fn standard_network() -> Network {
    Network {
        base_us: 200,
        jitter_us: 300,
        spike_per_mille: 10,
        spike_us: 5_000,
        slow_node: "e".to_string(),
        slow_extra_us: 1_500,
        read_service_us: 100,
        write_service_us: 150,
    }
}

/// The four configurations of `make load-test`: N = 3 with
/// ONE/ONE, QUORUM/QUORUM, ONE/ALL and ALL/ONE (read/write). Node c
/// crashes at 3 s and restarts at 6 s; heartbeats every 50 ms, phi 8.
pub fn standard_configs() -> Vec<SimConfig> {
    let mk = |name: &str, read, write| SimConfig {
        name: name.to_string(),
        read,
        write,
        workload: standard_workload(),
        network: standard_network(),
        outage: Some(Outage {
            node: "c".to_string(),
            crash_ms: 3_000,
            recover_ms: 6_000,
        }),
        timeout_ms: 50,
        retries: 1,
        heartbeat_ms: 50,
        phi_threshold: 8.0,
        storage: EngineConfig {
            memtable_bytes: 16 * 1024,
            ..EngineConfig::default()
        },
    };
    use Consistency::{All, One, Quorum};
    vec![
        mk("ONE / ONE", One, One),
        mk("QUORUM / QUORUM", Quorum, Quorum),
        mk("ONE / ALL", One, All),
        mk("ALL / ONE", All, One),
    ]
}

#[derive(Debug, Clone)]
struct Req {
    id: u64,
    first_us: u64,
    attempt: u32,
    read: bool,
    key: String,
    avoid: Vec<String>,
}

#[derive(Debug, Clone)]
enum Event {
    Request(Req),
    /// A read reaches a replica.
    ReplicaRead {
        op: u64,
        node: String,
    },
    /// The replica's reply reaches the client.
    ReadReply {
        op: u64,
        node: String,
        versions: Vec<Versioned>,
    },
    /// A write reaches its coordinator.
    Coordinate(u64),
    /// A copy of a write reaches the node it was sent to.
    ReplicaWrite(Copy),
    /// That node has stored the copy.
    Stored(Copy),
    /// An acknowledgement reaches the coordinator.
    CopyAck(u64),
    /// The coordinator's answer reaches the client.
    WriteAnswer(u64),
    /// The client stops waiting for this attempt.
    Timeout(u64),
    HeartbeatSend(String),
    HeartbeatArrive(String),
    Crash(String),
    Recover(String),
}

/// One copy of a write on its way.
#[derive(Debug, Clone)]
struct Copy {
    op: u64,
    key: String,
    target: Target,
    version: Versioned,
}

/// One attempt of a request while it is running.
struct Op {
    req: Req,
    /// The coordinator (writes).
    coordinator: String,
    /// Replies or acknowledgements it waits for.
    need: usize,
    /// Replicas asked (reads).
    asked: usize,
    replies: Vec<(String, Vec<Versioned>)>,
    acks: usize,
    /// The new version's clock (writes).
    clock: VClock,
}

struct Sim<'a> {
    cfg: &'a SimConfig,
    cluster: Cluster,
    rng: SplitMix64,
    heap: BinaryHeap<Reverse<(u64, u64)>>,
    events: HashMap<u64, Event>,
    seq: u64,
    ops: HashMap<u64, Op>,
    next_op: u64,
    busy_until: BTreeMap<String, u64>,
    replica_ops: BTreeMap<String, u64>,
    detectors: BTreeMap<String, PhiAccrual>,
    acked: HashMap<String, Vec<(u64, VClock)>>,
    read_hist: Histogram,
    write_hist: Histogram,
    report: SimReport,
}

impl Sim<'_> {
    fn push(&mut self, at_us: u64, e: Event) {
        self.seq += 1;
        self.events.insert(self.seq, e);
        self.heap.push(Reverse((at_us, self.seq)));
    }

    /// One-way delay to or from `node`.
    fn net(&mut self, node: &str) -> u64 {
        let n = &self.cfg.network;
        let mut d = n.base_us + self.rng.below(n.jitter_us + 1);
        if self.rng.below(1_000) < n.spike_per_mille {
            d += n.spike_us * (1 + self.rng.below(3));
        }
        if node == n.slow_node {
            d += n.slow_extra_us;
        }
        d
    }

    /// A replica serves the operation that arrives now: returns when done.
    /// Only ever called at the arrival's own event, so the queue is in
    /// arrival order. (Booking the slot when the request starts would let
    /// one delayed message hold up everything that arrives before it.)
    fn serve(&mut self, node: &str, now_us: u64, service: u64) -> u64 {
        let busy = self.busy_until.entry(node.to_string()).or_insert(0);
        let start = now_us.max(*busy);
        *busy = start + service;
        *self.replica_ops.entry(node.to_string()).or_insert(0) += 1;
        start + service
    }

    fn up_at(&self, node: &str, at_us: u64) -> bool {
        match &self.cfg.outage {
            Some(o) if o.node == node => {
                !(o.crash_ms * 1_000 <= at_us && at_us < o.recover_ms * 1_000)
            }
            _ => true,
        }
    }

    /// Update the cluster's view from the detectors at `now_us`; hand off
    /// hints to nodes that are trusted again.
    fn refresh(&mut self, now_us: u64) {
        let now_ms = now_us / 1_000;
        for n in NODES {
            let s = self.detectors[n].suspect(now_ms);
            if s == self.cluster.is_suspected(n) {
                continue;
            }
            self.cluster.set_suspected(n, s).expect("known node");
            let outage = self.cfg.outage.clone().filter(|o| o.node == n);
            if s {
                let up = self.up_at(n, now_us);
                match outage {
                    Some(o) if !up && self.report.detection_ms == 0 => {
                        self.report.detection_ms = now_ms - o.crash_ms;
                    }
                    _ if up => self.report.false_suspicions += 1,
                    _ => {}
                }
            } else {
                if let Some(o) = outage {
                    if now_ms >= o.recover_ms && self.report.rejoin_ms == 0 {
                        self.report.rejoin_ms = now_ms - o.recover_ms;
                    }
                }
                self.report.hints_delivered += self.cluster.handoff().len() as u64;
            }
        }
    }

    fn retry_or_fail(&mut self, mut req: Req, now_us: u64, avoid: Option<String>) {
        if req.attempt < self.cfg.retries {
            // Full jitter: a random wait in [0, 10 ms * 2^attempt).
            let cap = 10_000u64 << req.attempt;
            let backoff = self.rng.below(cap);
            req.attempt += 1;
            req.avoid.extend(avoid);
            self.report.retries += 1;
            self.push(now_us + backoff, Event::Request(req));
        } else {
            self.report.failed += 1;
        }
    }

    /// Register one attempt and its timeout.
    fn begin(&mut self, t: u64, op: Op) -> u64 {
        self.next_op += 1;
        self.ops.insert(self.next_op, op);
        let deadline = t + self.cfg.timeout_ms * 1_000;
        self.push(deadline, Event::Timeout(self.next_op));
        self.next_op
    }

    fn read(&mut self, req: Req, t: u64) {
        let need = self.cfg.read.replicas(3);
        let asked: Vec<String> = self
            .cluster
            .preference_list(&req.key)
            .into_iter()
            .filter(|n| self.cluster.believed_up(n))
            .collect();
        if asked.len() < need {
            // Too few replicas believed up: fail at once (Cassandra's
            // UnavailableException), no point in waiting or retrying now.
            self.report.failed += 1;
            self.report.unavailable += 1;
            return;
        }
        let op = Op {
            req,
            coordinator: String::new(),
            need,
            asked: asked.len(),
            replies: Vec::new(),
            acks: 0,
            clock: VClock::new(),
        };
        let op = self.begin(t, op);
        for node in asked {
            let there = t + self.net(&node);
            self.push(there, Event::ReplicaRead { op, node });
        }
    }

    fn replica_read(&mut self, op: u64, node: String, t: u64) {
        let Some(key) = self.ops.get(&op).map(|o| o.req.key.clone()) else {
            return; // the client has given up
        };
        if !self.up_at(&node, t) {
            return; // a crashed node never answers
        }
        let done = self.serve(&node, t, self.cfg.network.read_service_us);
        let versions = self.cluster.node(&node).expect("known").versions(&key);
        let back = done + self.net(&node);
        self.push(back, Event::ReadReply { op, node, versions });
    }

    fn read_reply(&mut self, id: u64, node: String, versions: Vec<Versioned>, t: u64) {
        let Some(op) = self.ops.get_mut(&id) else {
            return;
        };
        op.replies.push((node, versions));
        if op.replies.len() == op.need {
            let answer = reconcile(op.replies.iter().flat_map(|r| r.1.iter().cloned()));
            self.report.ok_reads += 1;
            self.read_hist.observe(t - op.req.first_us);
            // Stale: some write was acknowledged before this read started
            // and no returned version descends it.
            let acked = self.acked.get(&op.req.key).and_then(|v| {
                v.iter()
                    .filter(|(at, _)| *at <= op.req.first_us)
                    .max_by_key(|(at, _)| *at)
            });
            if acked.is_some_and(|(_, c)| !answer.iter().any(|v| v.clock.descends(c))) {
                self.report.stale_reads += 1;
            }
        }
        if op.replies.len() == op.asked {
            self.finish_read(id);
        }
    }

    /// Every reply is in, or the wait for the last ones is over.
    fn finish_read(&mut self, id: u64) {
        let op = self.ops.remove(&id).expect("running");
        self.report.read_repairs += self.cluster.repair(&op.req.key, &op.replies).len() as u64;
    }

    fn write(&mut self, req: Req, t: u64) {
        let coordinator = self
            .cluster
            .preference_list(&req.key)
            .into_iter()
            .find(|n| self.cluster.believed_up(n) && !req.avoid.contains(n));
        let Some(coordinator) = coordinator else {
            self.report.failed += 1;
            self.report.unavailable += 1;
            return;
        };
        let there = t + self.net(&coordinator);
        let op = Op {
            req,
            coordinator,
            need: self.cfg.write.replicas(3),
            asked: 0,
            replies: Vec::new(),
            acks: 0,
            clock: VClock::new(),
        };
        let op = self.begin(t, op);
        self.push(there, Event::Coordinate(op));
    }

    fn coordinate(&mut self, id: u64, t: u64) {
        let Some(op) = self.ops.get(&id) else {
            return;
        };
        let (coord, req) = (op.coordinator.clone(), op.req.clone());
        if !self.up_at(&coord, t) {
            return; // a crashed coordinator: the client will time out
        }
        // The coordinator writes on top of what it holds (a server-side
        // read-before-write, as when the client is the key's only writer).
        let ctx = self
            .cluster
            .node(&coord)
            .expect("known")
            .versions(&req.key)
            .iter()
            .fold(VClock::new(), |acc, v| acc.merge(&v.clock));
        let value = format!("v{}", req.id);
        let p = self
            .cluster
            .prepare_write(&coord, &req.key, Some(&value), &ctx)
            .expect("an up replica and a context of its own");
        self.ops.get_mut(&id).expect("running").clock = p.version.clock.clone();
        for target in p.targets {
            let copy = Copy {
                op: id,
                key: req.key.clone(),
                target,
                version: p.version.clone(),
            };
            if copy.target.node == coord {
                // Local copy first, so the next write through this
                // coordinator builds on it.
                let done = self.serve(&coord, t, self.cfg.network.write_service_us);
                self.cluster.deliver(&copy.key, &copy.target, &copy.version);
                self.push(done, Event::CopyAck(id));
            } else {
                let there = t + self.net(&copy.target.node);
                self.push(there, Event::ReplicaWrite(copy));
            }
        }
    }

    fn lost(&mut self, copy: &Copy) {
        if copy.target.hint_for.is_none() {
            self.report.lost_copies += 1;
        }
    }

    fn replica_write(&mut self, copy: Copy, t: u64) {
        if !self.up_at(&copy.target.node, t) {
            self.lost(&copy);
            return;
        }
        let service = self.cfg.network.write_service_us;
        let done = self.serve(&copy.target.node, t, service);
        self.push(done, Event::Stored(copy));
    }

    fn stored(&mut self, copy: Copy, t: u64) {
        if !self.cluster.deliver(&copy.key, &copy.target, &copy.version) {
            self.lost(&copy); // it crashed in the last moment
            return;
        }
        if copy.target.hint_for.is_some() {
            self.report.hints_stored += 1;
        }
        let back = t + self.net(&copy.target.node);
        self.push(back, Event::CopyAck(copy.op));
    }

    fn copy_ack(&mut self, id: u64, t: u64) {
        let Some(op) = self.ops.get_mut(&id) else {
            return;
        };
        op.acks += 1;
        let (enough, coord) = (op.acks == op.need, op.coordinator.clone());
        if enough && self.up_at(&coord, t) {
            let back = t + self.net(&coord);
            self.push(back, Event::WriteAnswer(id));
        }
    }

    fn write_answer(&mut self, id: u64, t: u64) {
        let Some(op) = self.ops.remove(&id) else {
            return;
        };
        self.report.ok_writes += 1;
        self.write_hist.observe(t - op.req.first_us);
        self.acked
            .entry(op.req.key)
            .or_default()
            .push((t, op.clock));
    }

    fn timeout(&mut self, id: u64, t: u64) {
        let Some(op) = self.ops.get(&id) else {
            return; // answered in time
        };
        if op.req.read && op.replies.len() >= op.need {
            // Answered long ago; a crashed replica never sent its reply.
            self.finish_read(id);
            return;
        }
        let op = self.ops.remove(&id).expect("running");
        // Another coordinator next time.
        let avoid = (!op.req.read).then_some(op.coordinator);
        self.retry_or_fail(op.req, t, avoid);
    }
}

fn empty_report(cfg: &SimConfig) -> SimReport {
    SimReport {
        name: cfg.name.clone(),
        r: cfg.read.replicas(3),
        w: cfg.write.replicas(3),
        requests: 0,
        reads: 0,
        writes: 0,
        ok_reads: 0,
        ok_writes: 0,
        failed: 0,
        unavailable: 0,
        retries: 0,
        ok_per_s: 0,
        stale_reads: 0,
        read_p50_us: 0,
        read_p95_us: 0,
        read_p99_us: 0,
        write_p50_us: 0,
        write_p95_us: 0,
        write_p99_us: 0,
        lost_copies: 0,
        hints_stored: 0,
        hints_delivered: 0,
        detection_ms: 0,
        rejoin_ms: 0,
        false_suspicions: 0,
        wal_replayed: 0,
        replica_ops_per_s: 0,
        busiest_node_pct: 0,
        read_repairs: 0,
        divergent_keys: 0,
        anti_entropy_repaired: 0,
        converged: false,
        write_amp_x100: 0,
    }
}

/// Run one configuration.
pub fn simulate(cfg: &SimConfig) -> SimReport {
    let w = cfg.workload;
    let cluster_cfg = Config {
        n: 3,
        r: cfg.read.replicas(3),
        w: cfg.write.replicas(3),
        storage: cfg.storage.clone(),
        ..Config::default()
    };
    let mut cluster = Cluster::new(cluster_cfg, &NODES).expect("valid config");
    cluster.use_failure_detector(true);
    let mut sim = Sim {
        cfg,
        cluster,
        rng: SplitMix64::new(w.seed),
        heap: BinaryHeap::new(),
        events: HashMap::new(),
        seq: 0,
        ops: HashMap::new(),
        next_op: 0,
        busy_until: BTreeMap::new(),
        replica_ops: BTreeMap::new(),
        detectors: NODES
            .iter()
            .map(|n| {
                (
                    n.to_string(),
                    PhiAccrual::new(cfg.phi_threshold, 1_000, cfg.heartbeat_ms),
                )
            })
            .collect(),
        acked: HashMap::new(),
        read_hist: Histogram::fine_us(),
        write_hist: Histogram::fine_us(),
        report: empty_report(cfg),
    };
    // Arrivals, spread evenly with a random offset inside each slot.
    let zipf = Zipf::new(w.keys);
    let gap = 1_000_000 / w.ops_per_s.max(1);
    let total = w.duration_ms * w.ops_per_s / 1_000;
    for id in 0..total {
        let at = id * gap + sim.rng.below(gap);
        let key = format!("key-{:04}", zipf.sample(&mut sim.rng));
        let read = sim.rng.percent(w.read_pct);
        sim.push(
            at,
            Event::Request(Req {
                id,
                first_us: at,
                attempt: 0,
                read,
                key,
                avoid: Vec::new(),
            }),
        );
    }
    for (i, n) in NODES.iter().enumerate() {
        sim.push(i as u64 * 7_000, Event::HeartbeatSend(n.to_string()));
    }
    if let Some(o) = &cfg.outage {
        sim.push(o.crash_ms * 1_000, Event::Crash(o.node.clone()));
        sim.push(o.recover_ms * 1_000, Event::Recover(o.node.clone()));
    }
    let end_us = w.duration_ms * 1_000;
    while let Some(Reverse((t, id))) = sim.heap.pop() {
        let ev = sim.events.remove(&id).expect("scheduled");
        sim.refresh(t);
        match ev {
            Event::Request(req) => {
                if req.attempt == 0 {
                    sim.report.requests += 1;
                    if req.read {
                        sim.report.reads += 1;
                    } else {
                        sim.report.writes += 1;
                    }
                }
                if req.read {
                    sim.read(req, t);
                } else {
                    sim.write(req, t);
                }
            }
            Event::ReplicaRead { op, node } => sim.replica_read(op, node, t),
            Event::ReadReply { op, node, versions } => sim.read_reply(op, node, versions, t),
            Event::Coordinate(op) => sim.coordinate(op, t),
            Event::ReplicaWrite(copy) => sim.replica_write(copy, t),
            Event::Stored(copy) => sim.stored(copy, t),
            Event::CopyAck(op) => sim.copy_ack(op, t),
            Event::WriteAnswer(op) => sim.write_answer(op, t),
            Event::Timeout(op) => sim.timeout(op, t),
            Event::HeartbeatSend(n) => {
                if sim.up_at(&n, t) {
                    let arrive = t + sim.net(&n);
                    sim.push(arrive, Event::HeartbeatArrive(n.clone()));
                }
                if t < end_us {
                    let next = t + cfg.heartbeat_ms * 1_000 + sim.rng.below(10_000);
                    sim.push(next, Event::HeartbeatSend(n));
                }
            }
            Event::HeartbeatArrive(n) => {
                sim.detectors
                    .get_mut(&n)
                    .expect("known")
                    .heartbeat(t / 1_000);
            }
            Event::Crash(n) => sim.cluster.crash(&n, 0).expect("known node"),
            Event::Recover(n) => {
                sim.cluster.recover(&n).expect("known node");
                sim.report.wal_replayed = sim
                    .cluster
                    .node(&n)
                    .and_then(|x| x.last_recovery())
                    .map_or(0, |r| r.replayed as u64);
            }
        }
    }
    // Wind down: trust everyone, hand off what is left, then count what
    // read repair and handoff did not fix and let anti-entropy fix it.
    for n in NODES {
        if sim.cluster.is_suspected(n) {
            sim.cluster.set_suspected(n, false).expect("known");
        }
    }
    sim.report.hints_delivered += sim.cluster.handoff().len() as u64;
    let keys: Vec<String> = (0..w.keys).map(|r| format!("key-{r:04}")).collect();
    let agree = |c: &Cluster, k: &str| {
        let r = c.replies(k);
        r.windows(2).all(|p| p[0].1 == p[1].1)
    };
    sim.report.divergent_keys = keys.iter().filter(|k| !agree(&sim.cluster, k)).count() as u64;
    sim.report.anti_entropy_repaired = sim
        .cluster
        .anti_entropy_all()
        .iter()
        .map(|r| r.repaired_keys.len() as u64)
        .sum();
    sim.report.converged = keys.iter().all(|k| agree(&sim.cluster, k));

    let secs = w.duration_ms / 1_000;
    let r = &mut sim.report;
    r.ok_per_s = (r.ok_reads + r.ok_writes) / secs.max(1);
    (r.read_p50_us, r.read_p95_us, r.read_p99_us) = sim.read_hist.percentiles();
    (r.write_p50_us, r.write_p95_us, r.write_p99_us) = sim.write_hist.percentiles();
    let ops: u64 = sim.replica_ops.values().sum();
    r.replica_ops_per_s = ops / secs.max(1);
    r.busiest_node_pct = sim.replica_ops.values().max().copied().unwrap_or(0) * 100 / ops.max(1);
    let amps: Vec<f64> = sim
        .cluster
        .nodes()
        .map(|n| n.engine().stats().write_amplification())
        .collect();
    r.write_amp_x100 = (amps.iter().sum::<f64>() / amps.len() as f64 * 100.0).round() as u64;
    sim.report
}

/// The storage benchmark's workload and engine.
#[derive(Debug, Clone)]
pub struct StorageBench {
    /// Name for the table.
    pub name: String,
    /// The engine.
    pub engine: EngineConfig,
    /// Writes (puts and deletes).
    pub writes: u64,
    /// Percent of writes that are deletes.
    pub delete_pct: u64,
    /// Distinct keys (Zipf-distributed, so hot keys are overwritten often).
    pub keys: usize,
    /// Value size, bytes.
    pub value_bytes: usize,
    /// Virtual ms between writes.
    pub ms_per_write: u64,
    /// Point lookups after the writes.
    pub gets: u64,
    /// Seed.
    pub seed: u64,
}

/// What one engine configuration did.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StorageReport {
    /// Name.
    pub name: String,
    /// Bytes users wrote.
    pub user_bytes: u64,
    /// Bytes written to disk (WAL, flushes, compactions).
    pub disk_bytes_written: u64,
    /// Write amplification with the WAL, x100.
    pub write_amp_x100: u64,
    /// Write amplification of the tables alone (flush and compaction), x100.
    pub table_write_amp_x100: u64,
    /// Blocks read per lookup, x100.
    pub read_amp_x100: u64,
    /// Tables consulted per lookup (range or Bloom check), x100.
    pub tables_checked_x100: u64,
    /// SSTable bytes per live byte, x100.
    pub space_amp_x100: u64,
    /// Compactions.
    pub compactions: u64,
    /// Tombstones purged after the grace period.
    pub tombstones_purged: u64,
    /// SSTables per level at the end.
    pub tables_per_level: Vec<usize>,
    /// SSTable bytes at the end.
    pub table_bytes: u64,
    /// Live bytes at the end.
    pub live_bytes: u64,
}

/// The three engines of `make load-test` (size-tiered, size-tiered without
/// Bloom filters, leveled): 20,000 writes (10% deletes) of 64-byte values
/// over 2,000 Zipf keys, one write per virtual ms, a 5 s tombstone grace
/// period, an 8 KB memtable; then 5,000 lookups.
pub fn standard_storage_benches() -> Vec<StorageBench> {
    let base = EngineConfig {
        memtable_bytes: 8 * 1024,
        gc_grace_ms: 5_000,
        ..EngineConfig::default()
    };
    let mk = |name: &str, compaction| StorageBench {
        name: name.to_string(),
        engine: EngineConfig {
            compaction,
            ..base.clone()
        },
        writes: 20_000,
        delete_pct: 10,
        keys: 2_000,
        value_bytes: 64,
        ms_per_write: 1,
        gets: 5_000,
        seed: 7,
    };
    let mut no_bloom = mk("size-tiered, no Bloom filters", Compaction::SIZE_TIERED);
    no_bloom.engine.bloom_bits_per_key = 0;
    vec![
        mk("size-tiered (4 to 32 tables)", Compaction::SIZE_TIERED),
        no_bloom,
        mk(
            "leveled (L1 32 KB, fanout 10)",
            Compaction::Leveled {
                l0_trigger: 4,
                base_bytes: 32 * 1024,
                fanout: 10,
                table_bytes: 8 * 1024,
            },
        ),
    ]
}

/// Run the storage benchmark on one engine configuration.
pub fn storage_bench(b: &StorageBench) -> StorageReport {
    let mut e = Engine::new(b.engine.clone());
    let mut rng = SplitMix64::new(b.seed);
    let zipf = Zipf::new(b.keys);
    let filler = "x".repeat(b.value_bytes.saturating_sub(8));
    for i in 0..b.writes {
        e.set_now(i * b.ms_per_write);
        let key = format!("user:{:05}", zipf.sample(&mut rng));
        let clock = VClock::from_entries(&[("a", i + 1)]);
        let v = if rng.percent(b.delete_pct) {
            Versioned::tombstone(clock)
        } else {
            Versioned::new(&format!("{i:08}{filler}"), clock)
        };
        e.put(&key, vec![v]);
    }
    e.flush();
    e.reset_read_stats();
    for _ in 0..b.gets {
        let key = format!("user:{:05}", zipf.sample(&mut rng));
        e.get(&key);
    }
    let s = e.stats();
    let x100 = |f: f64| (f * 100.0).round() as u64;
    StorageReport {
        name: b.name.clone(),
        user_bytes: s.user_bytes,
        disk_bytes_written: s.wal_bytes + s.flush_bytes + s.compaction_write_bytes,
        write_amp_x100: x100(s.write_amplification()),
        table_write_amp_x100: x100(s.table_write_amplification()),
        read_amp_x100: x100(s.read_amplification()),
        tables_checked_x100: x100(ratio(s.tables_checked, s.gets)),
        space_amp_x100: x100(e.space_amplification()),
        compactions: s.compactions,
        tombstones_purged: s.tombstones_purged,
        tables_per_level: e.levels().iter().map(Vec::len).collect(),
        table_bytes: e.table_bytes() as u64,
        live_bytes: e.live_bytes() as u64,
    }
}

/// The result of [`http_run`].
#[derive(Debug, Clone, PartialEq)]
pub struct HttpReport {
    /// Client threads.
    pub clients: u64,
    /// Requests sent (each client alternates PUT and GET).
    pub requests: u64,
    /// Responses that were not 200.
    pub errors: u64,
    /// GETs that did not return the value the same client had just written.
    pub wrong_values: u64,
    /// Requests `/metrics` counted as 200 on `/kv/`.
    pub metrics_ok: u64,
    /// Wall-clock duration, ms (machine-dependent).
    pub elapsed_ms: u64,
    /// Requests per second (machine-dependent).
    pub req_per_s: u64,
    /// Client-side latency p50, us (machine-dependent).
    pub p50_us: u64,
    /// p95, us.
    pub p95_us: u64,
    /// p99, us.
    pub p99_us: u64,
}

impl HttpReport {
    /// No errors, every client read its own write, and `/metrics` counted
    /// every request.
    pub fn is_correct(&self) -> bool {
        self.errors == 0 && self.wrong_values == 0 && self.metrics_ok == self.requests
    }
}

/// The value of one sample line in Prometheus text.
pub fn metric_value(text: &str, series: &str) -> Option<u64> {
    text.lines()
        .find_map(|l| l.strip_prefix(series)?.strip_prefix(' '))
        .and_then(|v| v.trim().parse().ok())
}

/// Start the store on 127.0.0.1:0 and have `clients` threads each send
/// `pairs` PUT-then-GET pairs on their own 20 keys (N 3, R 2, W 2).
pub fn http_run(clients: u64, pairs: u64) -> io::Result<HttpReport> {
    let cluster =
        Cluster::new(Config::default(), &NODES).map_err(|e| io::Error::other(e.to_string()))?;
    let service = Arc::new(KvService::new(cluster));
    let server = Server::start("127.0.0.1:0", service.clone().handler())?;
    let addr = server.local_addr();
    let hist = Arc::new(Histogram::latency_us());
    let tally = Arc::new(Mutex::new((0u64, 0u64))); // (errors, wrong values)
    let started = Instant::now();
    let handles: Vec<_> = (0..clients)
        .map(|c| {
            let (hist, tally) = (hist.clone(), tally.clone());
            std::thread::spawn(move || {
                let mut contexts: HashMap<String, String> = HashMap::new();
                for i in 0..pairs {
                    let key = format!("client{c}-k{}", i % 20);
                    let value = format!("c{c}-{i}");
                    let ctx = contexts.get(&key).cloned().unwrap_or_default();
                    let t = Instant::now();
                    let put = send(
                        addr,
                        "PUT",
                        &format!("/kv/{key}"),
                        &[("X-Context", &ctx)],
                        &value,
                    );
                    hist.observe(t.elapsed().as_micros() as u64);
                    let t = Instant::now();
                    let get = send(addr, "GET", &format!("/kv/{key}"), &[], "");
                    hist.observe(t.elapsed().as_micros() as u64);
                    let mut s = tally.lock().unwrap_or_else(|p| p.into_inner());
                    match put {
                        Ok((200, h, _)) => {
                            if let Some((_, v)) = h.iter().find(|(k, _)| k == "x-context") {
                                contexts.insert(key.clone(), v.clone());
                            }
                        }
                        _ => s.0 += 1,
                    }
                    match get {
                        Ok((200, _, body)) => {
                            if !body.contains(&format!("\"values\":[\"{value}\"]")) {
                                s.1 += 1;
                            }
                        }
                        _ => s.0 += 1,
                    }
                }
            })
        })
        .collect();
    for h in handles {
        h.join()
            .map_err(|_| io::Error::other("client thread panicked"))?;
    }
    let elapsed = started.elapsed();
    let (_, _, metrics) = send(addr, "GET", "/metrics", &[], "")?;
    server.shutdown();
    let (errors, wrong_values) = *tally.lock().unwrap_or_else(|p| p.into_inner());
    let requests = clients * pairs * 2;
    let ok = |ep: &str| {
        metric_value(
            &metrics,
            &format!("kv_requests_total{{endpoint=\"{ep}\",status=\"200\"}}"),
        )
        .unwrap_or(0)
    };
    let (p50_us, p95_us, p99_us) = hist.percentiles();
    Ok(HttpReport {
        clients,
        requests,
        errors,
        wrong_values,
        metrics_ok: ok("kv_put") + ok("kv_get"),
        elapsed_ms: elapsed.as_millis() as u64,
        req_per_s: (requests as f64 / elapsed.as_secs_f64().max(1e-9)) as u64,
        p50_us,
        p95_us,
        p99_us,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn short(read: Consistency, write: Consistency) -> SimConfig {
        let mut c = standard_configs().remove(0);
        c.read = read;
        c.write = write;
        c.workload.duration_ms = 4_000;
        c.workload.keys = 200;
        c.outage = Some(Outage {
            node: "c".into(),
            crash_ms: 1_000,
            recover_ms: 2_500,
        });
        c
    }

    /// The longest ordinary trip: no spike, not the slow node.
    fn one_way_us() -> u64 {
        let n = standard_network();
        n.base_us + n.jitter_us
    }

    #[test]
    fn quorums_never_read_stale_and_one_one_does() {
        use Consistency::*;
        let one = simulate(&short(One, One));
        let quorum = simulate(&short(Quorum, Quorum));
        for r in [&one, &quorum] {
            assert_eq!(
                r.ok_reads + r.ok_writes + r.failed,
                r.requests,
                "{}",
                r.name
            );
            assert!(r.converged, "{}", r.name);
            assert!(
                r.detection_ms > 500 && r.detection_ms < 2_000,
                "{}",
                r.detection_ms
            );
            assert_eq!(r.false_suspicions, 0);
            assert!(r.hints_stored > 0 && r.hints_delivered > 0);
            assert!(
                r.lost_copies > 0,
                "copies sent before the crash was detected"
            );
            assert!(r.wal_replayed > 0);
        }
        assert!(one.stale_reads > 0, "R + W <= N reads stale data");
        assert_eq!(quorum.stale_reads, 0, "R + W > N never does here");
        assert!(one.read_p99_us < quorum.read_p99_us);
        // The nodes are idle most of the time, and the fastest of three
        // replies is hardly ever a delayed one. If one late message held up
        // everybody behind it, this would be several times higher.
        let two_ways = 2 * (one_way_us() + standard_network().read_service_us);
        assert!(one.read_p99_us < two_ways, "{}", one.read_p99_us);
    }

    #[test]
    fn all_fails_while_a_replica_is_down() {
        use Consistency::*;
        let all = simulate(&short(All, One));
        assert!(all.unavailable > 0, "known-down replica: refused at once");
        assert!(all.error_rate() > 0.05, "{}", all.error_rate());
        let w_all = simulate(&short(One, All));
        assert!(
            w_all.failed > 0,
            "timeouts before the detector suspects the node"
        );
        assert!(
            w_all.error_rate() < all.error_rate(),
            "hints keep ALL writes going after detection"
        );
    }

    #[test]
    fn simulation_is_deterministic() {
        let c = short(Consistency::Quorum, Consistency::Quorum);
        assert_eq!(simulate(&c), simulate(&c));
    }

    #[test]
    fn leveled_trades_write_amplification_for_read_and_space() {
        let benches = standard_storage_benches();
        let st = storage_bench(&benches[0]);
        let nb = storage_bench(&benches[1]);
        let lv = storage_bench(&benches[2]);
        assert!(nb.read_amp_x100 > 2 * st.read_amp_x100, "{nb:?} {st:?}");
        assert!(
            lv.table_write_amp_x100 > st.table_write_amp_x100,
            "{lv:?} {st:?}"
        );
        assert!(lv.space_amp_x100 < st.space_amp_x100, "{lv:?} {st:?}");
        assert!(
            lv.tables_checked_x100 < st.tables_checked_x100,
            "{lv:?} {st:?}"
        );
        assert!(st.tombstones_purged > 0 && lv.tombstones_purged > 0);
    }

    #[test]
    fn metric_value_reads_prometheus_lines() {
        let t = "# TYPE x counter\nx{a=\"1\"} 5\nx_count 7\n";
        assert_eq!(metric_value(t, "x{a=\"1\"}"), Some(5));
        assert_eq!(metric_value(t, "x_count"), Some(7));
        assert_eq!(metric_value(t, "y"), None);
    }
}
