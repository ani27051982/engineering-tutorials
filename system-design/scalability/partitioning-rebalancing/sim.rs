//! The `make load-test` simulation: a discrete-event model on a virtual
//! clock that drives the real [`Cluster`] and [`Rebalancer`].
//!
//! **Workload** ([`Workload::standard`]): 60 s at 2,000 requests/s (30%
//! writes), 20,000 keys of 16 KiB (logical size), 20% of the keys get 80%
//! of the requests; 4 nodes, 64 partitions, 2 replicas; 8 client instances
//! with cached routing tables. A 5th node joins at 20 s; node `n2` crashes
//! at 40 s (declared dead 3 s later, after its 2 s lease has run out).
//!
//! **Model.** Each node is one FIFO queue: a live request occupies it for
//! an exponential service time (0.3 ms reads, 0.5 ms writes), and a copy
//! chunk occupies both the source and the target for `bytes / 250 MB/s`.
//! That shared queue is why an unthrottled rebalance hurts the p99 of live
//! traffic: requests wait behind copy chunks. A request to a crashed node
//! times out after 100 ms; a write whose follower is down waits 100 ms for
//! it. A client follows `MOVED` at once (with the owner in the answer),
//! retries `TRY_AGAIN` after 2 ms, and after a timeout or `UNAVAILABLE`
//! refreshes its routing table from the placement driver (1 ms) and backs
//! off 50 ms. A request fails after 4 attempts or 500 ms.
//!
//! **Checks.** Every acknowledged write is remembered; a read that returns
//! an older version than one acknowledged before the read started is a
//! stale read, and at the end every key's last acknowledged write must be
//! what the partition's leader holds (otherwise it is a lost write).
//!
//! Everything is seeded and integer or exactly specified floating point,
//! so the report is the same on every machine (and is checked against
//! `tests/regression/golden/loadtest.json`).
//!
//! Author: Animesh Kumar Dubey

use crate::cluster::{Advance, Cluster, ClusterConfig, NodeId, Op, Phase, Reply};
use crate::metrics::Histogram;
use crate::planner::{RebalanceConfig, Rebalancer, Strategy};
use crate::rng::SplitMix64;
use std::cmp::Reverse;
use std::collections::{BTreeMap, BTreeSet, BinaryHeap, HashMap};

/// The modelled workload and cluster.
#[derive(Debug, Clone)]
pub struct Workload {
    /// Seed for the requests (times, keys, reads or writes, clients) and,
    /// from a second generator, for the service times.
    pub seed: u64,
    /// Length of the run.
    pub duration_ms: u64,
    /// Client requests per second (Poisson arrivals).
    pub rate_per_s: u64,
    /// Keys, all written before the run starts.
    pub keys: u64,
    /// Logical size of a value.
    pub value_bytes: u64,
    /// Share of requests that are writes.
    pub write_share: f64,
    /// Share of keys that are hot.
    pub hot_keys_share: f64,
    /// Share of requests that go to the hot keys.
    pub hot_requests_share: f64,
    /// Starting nodes (ids `1..=nodes`).
    pub nodes: u32,
    /// Partitions.
    pub partitions: u32,
    /// Replicas per partition.
    pub replication: usize,
    /// When node `nodes + 1` joins.
    pub add_node_at_ms: u64,
    /// When `kill_node` crashes.
    pub kill_node_at_ms: u64,
    /// The node that crashes.
    pub kill_node: NodeId,
    /// Client instances, each with its own routing cache.
    pub clients: usize,
    /// Each client refreshes its whole table this often.
    pub client_refresh_ms: u64,
    /// Each node refreshes its own view this often.
    pub node_refresh_ms: u64,
    /// Mean service time of a read.
    pub read_service_us: f64,
    /// Mean service time of a write.
    pub write_service_us: f64,
    /// Client to node round trip.
    pub rtt_us: u64,
    /// Client to placement driver round trip (a table refresh).
    pub pd_rtt_us: u64,
    /// Disk and network bandwidth of a node for copy work.
    pub node_copy_bytes_per_s: u64,
    /// Silence before a client gives up on one attempt.
    pub attempt_timeout_ms: u64,
    /// A request fails after this long.
    pub deadline_ms: u64,
    /// A request fails after this many attempts.
    pub max_attempts: u32,
    /// Wait before retrying `TRY_AGAIN`.
    pub try_again_backoff_us: u64,
    /// Wait before retrying after a timeout or `UNAVAILABLE`.
    pub unavailable_backoff_us: u64,
    /// Heartbeat and failure-detection period.
    pub tick_ms: u64,
    /// Placement driver round trip between freeze and flip.
    pub flip_delay_us: u64,
}

impl Workload {
    /// The workload of the README's load-test table.
    pub fn standard() -> Self {
        Workload {
            seed: 42,
            duration_ms: 60_000,
            rate_per_s: 2_000,
            keys: 20_000,
            value_bytes: 16 * 1024,
            write_share: 0.3,
            hot_keys_share: 0.2,
            hot_requests_share: 0.8,
            nodes: 4,
            partitions: 64,
            replication: 2,
            add_node_at_ms: 20_000,
            kill_node_at_ms: 40_000,
            kill_node: 2,
            clients: 8,
            client_refresh_ms: 10_000,
            node_refresh_ms: 5_000,
            read_service_us: 300.0,
            write_service_us: 500.0,
            rtt_us: 200,
            pd_rtt_us: 1_000,
            node_copy_bytes_per_s: 250_000_000,
            attempt_timeout_ms: 100,
            deadline_ms: 500,
            max_attempts: 4,
            try_again_backoff_us: 2_000,
            unavailable_backoff_us: 50_000,
            tick_ms: 100,
            flip_delay_us: 2_000,
        }
    }
}

/// One configuration to compare.
#[derive(Debug, Clone)]
pub struct SimConfig {
    /// Name in the table.
    pub name: String,
    /// The rebalancer's settings.
    pub rebalance: RebalanceConfig,
    /// Copy chunks each migration keeps in flight.
    pub inflight_chunks: usize,
    /// Fenced flips (see [`crate::cluster`]).
    pub fenced: bool,
}

/// The four configurations of the README's table.
pub fn standard_configs() -> Vec<SimConfig> {
    let throttled = RebalanceConfig {
        strategy: Strategy::MinimalMoves,
        max_moves_per_node: 2,
        chunk_bytes: 1 << 20,
        bytes_per_s: Some(32 << 20),
    };
    let unthrottled = RebalanceConfig {
        max_moves_per_node: 4,
        bytes_per_s: None,
        ..throttled.clone()
    };
    vec![
        SimConfig {
            name: "mod-N placement, throttled".into(),
            rebalance: RebalanceConfig {
                strategy: Strategy::ModN,
                ..throttled.clone()
            },
            inflight_chunks: 1,
            fenced: true,
        },
        SimConfig {
            name: "minimal moves, unthrottled".into(),
            rebalance: unthrottled,
            inflight_chunks: 2,
            fenced: true,
        },
        SimConfig {
            name: "minimal moves, throttled 32 MiB/s".into(),
            rebalance: throttled.clone(),
            inflight_chunks: 1,
            fenced: true,
        },
        SimConfig {
            name: "throttled, flip NOT fenced (bug)".into(),
            rebalance: throttled,
            inflight_chunks: 1,
            fenced: false,
        },
    ]
}

/// What one configuration measured.
#[derive(Debug, Clone, PartialEq)]
pub struct SimReport {
    /// Configuration name.
    pub name: String,
    /// Client requests.
    pub requests: u64,
    /// Requests answered.
    pub ok: u64,
    /// Requests that failed (attempts or deadline exhausted).
    pub failed: u64,
    /// `100 x failed / requests`.
    pub error_pct: f64,
    /// Latency of successful requests, whole run.
    pub p50_us: u64,
    /// 95th percentile.
    pub p95_us: u64,
    /// 99th percentile.
    pub p99_us: u64,
    /// p99 before the first trigger (0 to 20 s).
    pub p99_steady_us: u64,
    /// p99 while the node-added rebalance ran.
    pub p99_add_us: u64,
    /// p99 of requests that started while the re-replication after the
    /// crash ran (from the node being declared dead to full recovery).
    pub p99_failure_us: u64,
    /// p99 of each second, microseconds.
    pub p99_by_second_us: Vec<u64>,
    /// Failed requests in each second.
    pub errors_by_second: Vec<u64>,
    /// Replica moves done after the node joined.
    pub add_moves: u64,
    /// MiB copied after the node joined.
    pub add_mib: f64,
    /// Seconds from the join to a balanced cluster.
    pub add_rebalance_s: f64,
    /// Replica moves done after the crash.
    pub failure_moves: u64,
    /// MiB copied after the crash.
    pub failure_mib: f64,
    /// Seconds from the crash to every partition fully replicated again.
    pub failure_recovery_s: f64,
    /// Followers promoted.
    pub promotions: u64,
    /// Leadership transfers.
    pub leader_transfers: u64,
    /// Longest write freeze of a flip, microseconds.
    pub max_freeze_us: u64,
    /// `MOVED` answers clients followed.
    pub redirects: u64,
    /// `TRY_AGAIN` answers.
    pub try_again: u64,
    /// `UNAVAILABLE` answers and timeouts.
    pub unavailable: u64,
    /// Reads older than a write acknowledged before they started.
    pub stale_reads: u64,
    /// Keys whose last acknowledged write is not on the leader at the end.
    pub lost_writes: u64,
}

#[derive(Debug, Clone)]
struct Req {
    id: u64,
    client: usize,
    key: u64,
    write: bool,
    start_us: u64,
    attempts: u32,
    /// Highest version acknowledged for the key when the request started.
    floor: u64,
}

#[derive(Debug, Clone)]
enum Ev {
    Arrival,
    Attempt(Req),
    Execute(Req, NodeId),
    Timeout(Req),
    Tick,
    ClientRefresh(usize),
    NodeRefresh,
    AddNode,
    KillNode,
    /// A migration's next chunk, or the next look at the pacer's budget.
    ChunkIssue(u64),
    ChunkDone(u64, bool),
    Flip(u64),
}

struct Sim<'a> {
    w: &'a Workload,
    cfg: &'a SimConfig,
    now: u64,
    seq: u64,
    heap: BinaryHeap<Reverse<(u64, u64, usize)>>,
    events: Vec<Option<Ev>>,
    /// Draws the requests only, so every configuration gets the same ones.
    arrivals: SplitMix64,
    /// Draws the service times.
    rng: SplitMix64,
    cluster: Cluster,
    reb: Rebalancer,
    busy: BTreeMap<NodeId, u64>,
    caches: Vec<Vec<(u64, Option<NodeId>)>>,
    acked: HashMap<u64, u64>,
    next_req: u64,
    flip_scheduled: BTreeSet<u64>,
    // measurements
    all: Histogram,
    steady: Histogram,
    add_window: Histogram,
    failure_window: Histogram,
    per_second: Vec<Histogram>,
    errors_by_second: Vec<u64>,
    requests: u64,
    ok: u64,
    failed: u64,
    redirects: u64,
    try_again: u64,
    unavailable: u64,
    stale_reads: u64,
    add_started: Option<u64>,
    add_done: Option<u64>,
    add_moves_base: (u64, u64),
    add_moves: (u64, u64),
    kill_at: Option<u64>,
    failure_replanned: bool,
    rereplication_started: Option<u64>,
    failure_done: Option<u64>,
    failure_base: (u64, u64),
    failure_moves: (u64, u64),
}

fn key_name(k: u64) -> String {
    format!("key:{k:05}")
}

impl<'a> Sim<'a> {
    fn new(w: &'a Workload, cfg: &'a SimConfig) -> Self {
        let ccfg = ClusterConfig {
            partitions: w.partitions,
            replication: w.replication,
            fenced: cfg.fenced,
            lease_ms: 2_000,
            failure_timeout_ms: 3_000,
        };
        let nodes: Vec<NodeId> = (1..=w.nodes).collect();
        let mut cluster = Cluster::new(ccfg, &nodes).expect("valid cluster");
        // Preload every key.
        for k in 0..w.keys {
            let key = key_name(k);
            let p = cluster.partition_of(&key);
            let r = cluster.table().routes[p as usize].clone();
            let reply = cluster.handle(
                r.leader().unwrap(),
                &key,
                r.epoch,
                Op::Put {
                    value: "v0".into(),
                    size: w.value_bytes,
                },
            );
            assert!(matches!(reply, Reply::Written { .. }));
        }
        let caches = (0..w.clients)
            .map(|_| {
                cluster
                    .table()
                    .routes
                    .iter()
                    .map(|r| (r.epoch, r.leader()))
                    .collect()
            })
            .collect();
        let seconds = (w.duration_ms / 1000) as usize + 2;
        Sim {
            w,
            cfg,
            now: 0,
            seq: 0,
            heap: BinaryHeap::new(),
            events: Vec::new(),
            arrivals: SplitMix64::new(w.seed),
            rng: SplitMix64::new(w.seed + 1),
            cluster,
            reb: Rebalancer::new(cfg.rebalance.clone()),
            busy: BTreeMap::new(),
            caches,
            acked: HashMap::new(),
            next_req: 0,
            flip_scheduled: BTreeSet::new(),
            all: Histogram::fine_us(),
            steady: Histogram::fine_us(),
            add_window: Histogram::fine_us(),
            failure_window: Histogram::fine_us(),
            per_second: (0..seconds).map(|_| Histogram::fine_us()).collect(),
            errors_by_second: vec![0; seconds],
            requests: 0,
            ok: 0,
            failed: 0,
            redirects: 0,
            try_again: 0,
            unavailable: 0,
            stale_reads: 0,
            add_started: None,
            add_done: None,
            add_moves_base: (0, 0),
            add_moves: (0, 0),
            kill_at: None,
            failure_replanned: false,
            rereplication_started: None,
            failure_done: None,
            failure_base: (0, 0),
            failure_moves: (0, 0),
        }
    }

    fn at(&mut self, t: u64, ev: Ev) {
        self.seq += 1;
        self.events.push(Some(ev));
        self.heap
            .push(Reverse((t, self.seq, self.events.len() - 1)));
    }

    fn pick_key(&mut self) -> u64 {
        let hot = ((self.w.keys as f64) * self.w.hot_keys_share) as u64;
        if self.arrivals.chance(self.w.hot_requests_share) {
            self.arrivals.below(hot)
        } else {
            hot + self.arrivals.below(self.w.keys - hot)
        }
    }

    fn refresh_cache(&mut self, client: usize) {
        self.caches[client] = self
            .cluster
            .table()
            .routes
            .iter()
            .map(|r| (r.epoch, r.leader()))
            .collect();
    }

    fn retry(&mut self, mut r: Req, delay_us: u64, refresh: bool) {
        let t = self.now + delay_us;
        if r.attempts >= self.w.max_attempts || t > r.start_us + self.w.deadline_ms * 1000 {
            self.failed += 1;
            let s = (self.now / 1_000_000) as usize;
            if s < self.errors_by_second.len() {
                self.errors_by_second[s] += 1;
            }
            return;
        }
        if refresh {
            self.refresh_cache(r.client);
        }
        r.attempts += 1;
        self.at(t, Ev::Attempt(r));
    }

    /// The answer reaches the client half a round trip after the node.
    fn done(&mut self, r: &Req, version: u64) {
        let lat = self.now + self.w.rtt_us / 2 - r.start_us;
        self.ok += 1;
        self.all.observe(lat);
        if r.start_us < self.w.add_node_at_ms * 1000 {
            self.steady.observe(lat);
        }
        if let Some(s) = self.add_started {
            if r.start_us >= s && self.add_done.is_none_or(|d| r.start_us <= d) {
                self.add_window.observe(lat);
            }
        }
        if let Some(k) = self.rereplication_started {
            if r.start_us >= k && self.failure_done.is_none_or(|d| r.start_us <= d) {
                self.failure_window.observe(lat);
            }
        }
        let sec = (r.start_us / 1_000_000) as usize;
        if sec < self.per_second.len() {
            self.per_second[sec].observe(lat);
        }
        if r.write {
            let e = self.acked.entry(r.key).or_insert(0);
            *e = (*e).max(version);
        } else if version < r.floor {
            self.stale_reads += 1;
        }
    }

    fn node_work(&mut self, node: NodeId, start: u64, dur: u64) -> u64 {
        let b = self.busy.entry(node).or_insert(0);
        let s = (*b).max(start);
        *b = s + dur;
        *b
    }

    fn service(&mut self, write: bool) -> u64 {
        let mean = if write {
            self.w.write_service_us
        } else {
            self.w.read_service_us
        };
        self.rng.exp(mean) as u64 + 1
    }

    fn start_ready(&mut self) {
        let (started, _) = self.reb.start_ready(&mut self.cluster);
        for id in started {
            for _ in 0..self.cfg.inflight_chunks {
                self.at(self.now, Ev::ChunkIssue(id));
            }
        }
        self.check_idle();
    }

    fn moves_and_bytes(&self) -> (u64, u64) {
        (
            self.cluster.stats.moves_done,
            self.cluster.stats.bytes_moved,
        )
    }

    fn check_idle(&mut self) {
        if !self.reb.idle(&self.cluster) {
            return;
        }
        if self.add_started.is_some() && self.add_done.is_none() {
            self.add_done = Some(self.now);
            let (m, b) = self.moves_and_bytes();
            self.add_moves = (m - self.add_moves_base.0, b - self.add_moves_base.1);
        }
        if self.failure_replanned && self.failure_done.is_none() {
            self.failure_done = Some(self.now);
            let (m, b) = self.moves_and_bytes();
            self.failure_moves = (m - self.failure_base.0, b - self.failure_base.1);
        }
    }

    fn handle(&mut self, ev: Ev) {
        let w = self.w;
        match ev {
            Ev::Arrival => {
                let key = self.pick_key();
                let write = self.arrivals.chance(w.write_share);
                let client = self.arrivals.below(w.clients as u64) as usize;
                self.next_req += 1;
                self.requests += 1;
                let r = Req {
                    id: self.next_req,
                    client,
                    key,
                    write,
                    start_us: self.now,
                    attempts: 1,
                    floor: self.acked.get(&key).copied().unwrap_or(0),
                };
                self.at(self.now, Ev::Attempt(r));
                let gap = self.arrivals.exp(1e6 / w.rate_per_s as f64) as u64;
                if self.now + gap < w.duration_ms * 1000 {
                    self.at(self.now + gap, Ev::Arrival);
                }
            }
            Ev::Attempt(r) => {
                let key = key_name(r.key);
                let p = self.cluster.partition_of(&key) as usize;
                let (_, leader) = self.caches[r.client][p];
                let Some(node) = leader else {
                    self.unavailable += 1;
                    self.retry(r, w.pd_rtt_us + w.unavailable_backoff_us, true);
                    return;
                };
                let up = self.cluster.nodes().get(&node).is_some_and(|s| s.up);
                if !up {
                    self.at(self.now + w.attempt_timeout_ms * 1000, Ev::Timeout(r));
                    return;
                }
                let svc = self.service(r.write);
                let end = self.node_work(node, self.now + w.rtt_us / 2, svc);
                self.at(end, Ev::Execute(r, node));
            }
            Ev::Timeout(r) => {
                self.unavailable += 1;
                self.retry(r, w.pd_rtt_us + w.unavailable_backoff_us, true);
            }
            Ev::Execute(r, node) => {
                let key = key_name(r.key);
                let p = self.cluster.partition_of(&key) as usize;
                let (epoch, _) = self.caches[r.client][p];
                let op = if r.write {
                    Op::Put {
                        value: format!("v{}", r.id),
                        size: w.value_bytes,
                    }
                } else {
                    Op::Get
                };
                match self.cluster.handle(node, &key, epoch, op) {
                    Reply::Found(e) => self.done(&r, e.map_or(0, |e| e.version)),
                    Reply::Written { version } => self.done(&r, version),
                    Reply::Moved {
                        partition,
                        leader,
                        epoch,
                    } => {
                        self.redirects += 1;
                        self.caches[r.client][partition as usize] = (epoch, leader);
                        self.retry(r, w.rtt_us / 2, false);
                    }
                    Reply::TryAgain { .. } => {
                        self.try_again += 1;
                        self.retry(r, w.rtt_us / 2 + w.try_again_backoff_us, false);
                    }
                    Reply::Unavailable { reason } => {
                        self.unavailable += 1;
                        // A leader waiting on a dead follower answers after its timeout.
                        let wait = if reason.starts_with("replica") {
                            w.attempt_timeout_ms * 1000
                        } else {
                            0
                        };
                        self.retry(
                            r,
                            wait + w.rtt_us / 2 + w.pd_rtt_us + w.unavailable_backoff_us,
                            true,
                        );
                    }
                }
            }
            Ev::Tick => {
                let dead = self.cluster.tick(self.now / 1000);
                if !dead.is_empty() {
                    self.failure_base = self.moves_and_bytes();
                    self.reb.replan(&self.cluster, "node failed");
                    self.failure_replanned = true;
                    self.rereplication_started.get_or_insert(self.now);
                    self.failure_done = None;
                }
                self.start_ready();
                if self.now + w.tick_ms * 1000 <= w.duration_ms * 1000 + 30_000_000 {
                    self.at(self.now + w.tick_ms * 1000, Ev::Tick);
                }
            }
            Ev::ClientRefresh(c) => {
                self.refresh_cache(c);
                if self.now < w.duration_ms * 1000 {
                    self.at(self.now + w.client_refresh_ms * 1000, Ev::ClientRefresh(c));
                }
            }
            Ev::NodeRefresh => {
                self.cluster.refresh_all_nodes();
                if self.now < w.duration_ms * 1000 {
                    self.at(self.now + w.node_refresh_ms * 1000, Ev::NodeRefresh);
                }
            }
            Ev::AddNode => {
                self.cluster.add_node(w.nodes + 1);
                self.add_started = Some(self.now);
                self.add_moves_base = self.moves_and_bytes();
                self.reb.replan(&self.cluster, "node added");
                self.start_ready();
            }
            Ev::KillNode => {
                self.cluster.kill(w.kill_node);
                self.kill_at = Some(self.now);
            }
            Ev::ChunkIssue(id) => {
                let Some(m) = self.cluster.migrations().get(&id).cloned() else {
                    return;
                };
                if !matches!(m.phase, Phase::Copying | Phase::CatchingUp) {
                    return;
                }
                let Some(src) = self.cluster.table().routes[m.partition as usize].leader() else {
                    return;
                };
                let nodes = [src, m.to];
                // As the service does: wait until both nodes have budget, then
                // book the bytes really copied, not a full chunk.
                let free = nodes.iter().map(|&n| self.reb.pacer.free_at(n)).max();
                if let Some(t) = free.filter(|&t| t > self.now) {
                    self.at(t, Ev::ChunkIssue(id));
                    return;
                }
                let adv = self.cluster.advance(id, self.reb.cfg.chunk_bytes);
                let (bytes, ready) = match adv {
                    Advance::Progress(b) => (b, false),
                    Advance::ReadyToFlip(b) => (b, true),
                    Advance::Idle => return,
                };
                self.reb.pacer.reserve(&nodes, bytes, self.now);
                let dur = bytes * 1_000_000 / w.node_copy_bytes_per_s;
                let src_done = self.node_work(src, self.now, dur);
                let dst_done = self.node_work(m.to, src_done - dur.min(src_done), dur);
                self.at(src_done.max(dst_done), Ev::ChunkDone(id, ready));
            }
            Ev::ChunkDone(id, ready) => {
                if ready {
                    if self.flip_scheduled.insert(id) {
                        self.at(self.now + w.flip_delay_us, Ev::Flip(id));
                    }
                } else {
                    self.at(self.now, Ev::ChunkIssue(id));
                }
            }
            Ev::Flip(id) => {
                let frozen = self
                    .cluster
                    .migrations()
                    .get(&id)
                    .is_some_and(|m| m.phase == Phase::Frozen);
                if frozen {
                    let _ = self.cluster.flip(id);
                }
                self.start_ready();
            }
        }
    }

    fn run(mut self) -> SimReport {
        let w = self.w;
        self.at(0, Ev::Arrival);
        self.at(0, Ev::Tick);
        self.at(w.node_refresh_ms * 1000, Ev::NodeRefresh);
        for c in 0..w.clients {
            // Staggered so the clients do not refresh together.
            let first = w.client_refresh_ms * 1000 * (c as u64 + 1) / w.clients as u64;
            self.at(first, Ev::ClientRefresh(c));
        }
        self.at(w.add_node_at_ms * 1000, Ev::AddNode);
        self.at(w.kill_node_at_ms * 1000, Ev::KillNode);
        let end = w.duration_ms * 1000 + 30_000_000;
        let mut freeze_max_us = 0u64;
        let mut frozen_since: BTreeMap<u64, u64> = BTreeMap::new();
        while let Some(Reverse((t, _, idx))) = self.heap.pop() {
            if t > end {
                break;
            }
            self.now = t;
            // The cluster's own clock (ms) follows the simulation.
            self.cluster.set_now(t / 1000);
            let ev = self.events[idx].take().expect("event once");
            let flip_id = if let Ev::Flip(id) = &ev {
                Some(*id)
            } else {
                None
            };
            self.handle(ev);
            // Freeze time in microseconds: from the chunk that froze to the flip.
            for id in self.cluster.active_migrations() {
                if self.cluster.migrations()[&id].phase == Phase::Frozen {
                    frozen_since.entry(id).or_insert(t);
                }
            }
            if let Some(id) = flip_id {
                // Unfenced flips freeze nothing (that is the bug).
                if let Some(s) = frozen_since
                    .remove(&id)
                    .filter(|_| self.cluster.config().fenced)
                {
                    freeze_max_us = freeze_max_us.max(t - s);
                }
            }
            if self.heap.is_empty()
                || (t > w.duration_ms * 1000
                    && self.reb.idle(&self.cluster)
                    && self.ok + self.failed == self.requests)
            {
                break;
            }
        }
        // Lost writes: the leader must hold every key's last acknowledged write.
        let mut lost = 0;
        for (&k, &v) in &self.acked {
            let have = self
                .cluster
                .read_authoritative(&key_name(k))
                .map_or(0, |e| e.version);
            if have < v {
                lost += 1;
            }
        }
        let pct = |h: &Histogram| h.percentiles();
        let (p50, p95, p99) = pct(&self.all);
        let secs = (w.duration_ms / 1000) as usize;
        let p99_by_second: Vec<u64> = self.per_second[..secs]
            .iter()
            .map(|h| h.percentiles().2)
            .collect();
        let mib = |b: u64| ((b as f64 / (1 << 20) as f64) * 10.0).round() / 10.0;
        let secs_between = |a: Option<u64>, b: Option<u64>| match (a, b) {
            (Some(a), Some(b)) => ((b - a) as f64 / 100_000.0).round() / 10.0,
            _ => -1.0,
        };
        SimReport {
            name: self.cfg.name.clone(),
            requests: self.requests,
            ok: self.ok,
            failed: self.failed,
            error_pct: ((self.failed as f64 * 100.0 / self.requests as f64) * 1000.0).round()
                / 1000.0,
            p50_us: p50,
            p95_us: p95,
            p99_us: p99,
            p99_steady_us: self.steady.percentiles().2,
            p99_add_us: self.add_window.percentiles().2,
            p99_failure_us: self.failure_window.percentiles().2,
            p99_by_second_us: p99_by_second,
            errors_by_second: self.errors_by_second[..secs].to_vec(),
            add_moves: self.add_moves.0,
            add_mib: mib(self.add_moves.1),
            add_rebalance_s: secs_between(self.add_started, self.add_done),
            failure_moves: self.failure_moves.0,
            failure_mib: mib(self.failure_moves.1),
            failure_recovery_s: secs_between(self.kill_at, self.failure_done),
            promotions: self.cluster.stats.promotions,
            leader_transfers: self.cluster.stats.leader_transfers,
            max_freeze_us: freeze_max_us,
            redirects: self.redirects,
            try_again: self.try_again,
            unavailable: self.unavailable,
            stale_reads: self.stale_reads,
            lost_writes: lost,
        }
    }
}

/// Run one configuration on a workload.
pub fn simulate(w: &Workload, cfg: &SimConfig) -> SimReport {
    Sim::new(w, cfg).run()
}

/// The standard workload under the standard configurations.
pub fn run_standard() -> (Workload, Vec<SimReport>) {
    let w = Workload::standard();
    let reports = standard_configs().iter().map(|c| simulate(&w, c)).collect();
    (w, reports)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn small() -> Workload {
        Workload {
            duration_ms: 12_000,
            rate_per_s: 500,
            keys: 2_000,
            add_node_at_ms: 3_000,
            kill_node_at_ms: 7_000,
            ..Workload::standard()
        }
    }

    #[test]
    fn every_request_is_answered_or_failed_and_nothing_is_lost() {
        let w = small();
        let r = simulate(&w, &standard_configs()[2]);
        assert_eq!(r.ok + r.failed, r.requests, "{r:?}");
        assert_eq!(r.lost_writes, 0);
        assert_eq!(r.stale_reads, 0);
        assert!(r.add_moves > 0 && r.failure_moves > 0, "{r:?}");
        assert!(
            r.add_rebalance_s > 0.0 && r.failure_recovery_s > 3.0,
            "{r:?}"
        );
        assert!(
            r.failed > 0,
            "the crash costs some requests before detection"
        );
    }

    #[test]
    fn the_simulation_is_deterministic() {
        let w = small();
        let c = &standard_configs()[1];
        assert_eq!(simulate(&w, c), simulate(&w, c));
    }

    #[test]
    fn an_unfenced_flip_loses_acknowledged_writes() {
        let w = small();
        let r = simulate(&w, &standard_configs()[3]);
        assert!(r.lost_writes > 0, "{r:?}");
    }
}
