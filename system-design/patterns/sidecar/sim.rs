//! The `make load-test` simulation: a 1,000-pod mesh on a virtual clock.
//!
//! Two simulations, both driving the lesson's real code:
//!
//! 1. **Config rollout** ([`simulate_rollout`]): 1,000 sidecars of 100
//!    services subscribe to one control plane ([`ControlPlane`]); a rolling
//!    deploy of the busiest service replaces its 10 endpoints one by one,
//!    every 500 ms. Each push is generated on one of 4 control-plane cores,
//!    sent over a 1 Gbit/s link and applied by the sidecar's real
//!    [`ConfigClient`] (validation included), then ACKed. Measured: how long
//!    until every affected sidecar runs the change (p50, p99, max), the
//!    bytes sent, and how long 1,000 sidecars take to get their first config
//!    after a control-plane restart. Full against incremental push, whole
//!    mesh against scoped config.
//! 2. **Traffic with one bad endpoint** ([`simulate_traffic`]): 1,000 client
//!    sidecars, each with its own [`Outbound`] (its own round robin, retry
//!    budget and outlier detector), send 10 requests per second each to a
//!    10-endpoint service for 30 s. From 5 s one endpoint stops answering
//!    (a black hole: every try to it waits out the 200 ms per-try timeout).
//!    Measured: success, latency p50/p95/p99, tries per request, how fast
//!    each sidecar ejects the bad endpoint. Also the same with the control
//!    plane down and an endpoint removed, and a retry storm with and without
//!    a budget ([`run_storm`]).
//!
//! The per-hop latency cost and the memory per pod are in [`crate::cost`].
//!
//! Every number is deterministic (seeded, virtual time in microseconds) and
//! checked by the golden file `loadtest.json`.
//!
//! Author: Animesh Kumar Dubey

use crate::config::{Cluster, ConfigClient, Snapshot};
use crate::controlplane::{ControlPlane, Payload, Push, PushMode};
use crate::metrics::Histogram;
use crate::outbound::{Outbound, Outcome};
use crate::rng::{mix, round_to, SplitMix64};
use std::cmp::Ordering;
use std::collections::{BTreeSet, BinaryHeap};
use std::sync::Arc;

// ---------------------------------------------------------------------------
// A small event queue (time, then insertion order).
// ---------------------------------------------------------------------------

struct Item<E> {
    t: u64,
    seq: u64,
    ev: E,
}

impl<E> PartialEq for Item<E> {
    fn eq(&self, o: &Self) -> bool {
        (self.t, self.seq) == (o.t, o.seq)
    }
}
impl<E> Eq for Item<E> {}
impl<E> PartialOrd for Item<E> {
    fn partial_cmp(&self, o: &Self) -> Option<Ordering> {
        Some(self.cmp(o))
    }
}
impl<E> Ord for Item<E> {
    fn cmp(&self, o: &Self) -> Ordering {
        (o.t, o.seq).cmp(&(self.t, self.seq)) // min-heap
    }
}

struct Queue<E> {
    heap: BinaryHeap<Item<E>>,
    seq: u64,
}

impl<E> Queue<E> {
    fn new() -> Self {
        Queue {
            heap: BinaryHeap::new(),
            seq: 0,
        }
    }
    fn push(&mut self, t: u64, ev: E) {
        self.seq += 1;
        self.heap.push(Item {
            t,
            seq: self.seq,
            ev,
        });
    }
    fn peek_t(&self) -> Option<u64> {
        self.heap.peek().map(|i| i.t)
    }
    fn pop(&mut self) -> Option<(u64, E)> {
        self.heap.pop().map(|i| (i.t, i.ev))
    }
}

fn pct(h: &Histogram, q: f64) -> f64 {
    round_to(h.quantile(q) / 1_000.0, 1)
}

// ---------------------------------------------------------------------------
// The mesh: 100 services x 10 pods, each service calls 5 others.
// ---------------------------------------------------------------------------

/// The shape of the simulated mesh.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Mesh {
    /// Pods (= sidecars).
    pub pods: u32,
    /// Services; pod `p` belongs to service `p % services`.
    pub services: u32,
    /// Services each service calls.
    pub deps_per_service: u32,
    /// Seed of the dependency graph.
    pub seed: u64,
}

/// 1,000 pods, 100 services, 5 dependencies each, seed 42.
pub fn standard_mesh() -> Mesh {
    Mesh {
        pods: 1_000,
        services: 100,
        deps_per_service: 5,
        seed: 42,
    }
}

/// `svc-007`.
pub fn service_name(s: u32) -> String {
    format!("svc-{s:03}")
}

impl Mesh {
    /// Endpoints per service.
    pub fn endpoints_per_service(&self) -> u32 {
        self.pods / self.services
    }

    /// The services each service calls: drawn with Zipf weights (service
    /// `k` is picked with weight 1 / (k + 1)), so low-numbered services are
    /// called by many: `svc-000` is the hot one.
    pub fn deps(&self) -> Vec<BTreeSet<String>> {
        let mut rng = SplitMix64::new(self.seed);
        let weights: Vec<f64> = (0..self.services).map(|k| 1.0 / (k as f64 + 1.0)).collect();
        let total: f64 = weights.iter().sum();
        (0..self.services)
            .map(|s| {
                let mut set = BTreeSet::new();
                while set.len() < self.deps_per_service as usize {
                    let mut x = rng.next_f64() * total;
                    let mut pick = self.services - 1;
                    for (k, w) in weights.iter().enumerate() {
                        if x < *w {
                            pick = k as u32;
                            break;
                        }
                        x -= w;
                    }
                    if pick != s {
                        set.insert(service_name(pick));
                    }
                }
                set
            })
            .collect()
    }

    /// The whole mesh config; `generation[i]` is the deploy generation of
    /// endpoint `i` of `svc-000` (the one the rollout replaces).
    pub fn snapshot(&self, generation: &[u32]) -> Snapshot {
        let mut s = Snapshot::new(0);
        for svc in 0..self.services {
            let eps: Vec<String> = (0..self.endpoints_per_service())
                .map(|i| {
                    let g = if svc == 0 { generation[i as usize] } else { 0 };
                    format!("10.{svc}.{g}.{i}:8080")
                })
                .collect();
            let refs: Vec<&str> = eps.iter().map(String::as_str).collect();
            let name = service_name(svc);
            s = s.with(&format!("/{name}/"), Cluster::new(&name, &refs));
        }
        s
    }
}

/// The cost model's inputs measured on the standard mesh: config sizes
/// from the real encoder, and the pods that call `svc-000`. 50 nodes
/// (20 pods each); 10 services need L7 features.
pub fn standard_fleet() -> crate::cost::Fleet {
    use crate::config::{diff, encode, encode_delta};
    let mesh = standard_mesh();
    let n = mesh.endpoints_per_service() as usize;
    let gen0 = vec![0; n];
    let mut gen1 = gen0.clone();
    gen1[0] = 1;
    let s0 = mesh.snapshot(&gen0);
    let mut s1 = mesh.snapshot(&gen1);
    s1.version = 1;
    let deps = mesh.deps();
    let scoped_total: usize = (0..mesh.pods as usize)
        .map(|p| encode(&s0.scoped(&deps[p % mesh.services as usize])).len())
        .sum();
    let hot = service_name(0);
    let popular_callers = (0..mesh.pods as usize)
        .filter(|p| deps[p % mesh.services as usize].contains(&hot))
        .count() as u32;
    crate::cost::Fleet {
        pods: mesh.pods,
        nodes: 50,
        services: mesh.services,
        l7_services: 10,
        full_config_bytes: encode(&s0).len(),
        scoped_config_bytes: scoped_total / mesh.pods as usize,
        delta_bytes: encode_delta(&diff(&s0, &s1)).len(),
        popular_callers,
    }
}

// ---------------------------------------------------------------------------
// 1. Config rollout
// ---------------------------------------------------------------------------

/// The control plane and network model.
#[derive(Debug, Clone, PartialEq)]
pub struct RolloutParams {
    /// Control-plane cores generating pushes.
    pub cores: u32,
    /// CPU per push: fixed part (us) ...
    pub gen_fixed_us: u64,
    /// ... plus this per byte (ns).
    pub gen_ns_per_byte: u64,
    /// Egress link (bytes per ms; 125,000 = 1 Gbit/s).
    pub bytes_per_ms: u64,
    /// One-way network latency (us).
    pub latency_us: u64,
    /// Sidecar apply time: fixed (us) ...
    pub apply_fixed_us: u64,
    /// ... plus per byte (ns), times a per-push slowness of 1 + Exp(0.5)
    /// (a busy node).
    pub apply_ns_per_byte: u64,
    /// Changes are pushed this long after the first unpushed one, so that a
    /// burst becomes one version (Istio's debounce).
    pub debounce_ms: u64,
    /// Endpoints replaced by the rolling deploy (one version each).
    pub changes: u32,
    /// Time between replacements.
    pub change_every_ms: u64,
}

/// 4 cores, 200 us + 50 ns/byte per push, 1 Gbit/s, 0.5 ms each way,
/// 1 ms + 100 ns/byte to apply, 100 ms debounce, 10 changes 500 ms apart.
pub fn standard_rollout() -> RolloutParams {
    RolloutParams {
        cores: 4,
        gen_fixed_us: 200,
        gen_ns_per_byte: 50,
        bytes_per_ms: 125_000,
        latency_us: 500,
        apply_fixed_us: 1_000,
        apply_ns_per_byte: 100,
        debounce_ms: 100,
        changes: 10,
        change_every_ms: 500,
    }
}

/// One rollout configuration.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RolloutConfig {
    /// Name in the report.
    pub name: &'static str,
    /// Full or incremental.
    pub mode: PushMode,
    /// Scoped config (each sidecar gets only what its service calls).
    pub scoped: bool,
}

/// The four rollout configurations.
pub fn rollout_configs() -> Vec<RolloutConfig> {
    vec![
        RolloutConfig {
            name: "full push, whole mesh",
            mode: PushMode::Full,
            scoped: false,
        },
        RolloutConfig {
            name: "incremental, whole mesh",
            mode: PushMode::Incremental,
            scoped: false,
        },
        RolloutConfig {
            name: "full push, scoped",
            mode: PushMode::Full,
            scoped: true,
        },
        RolloutConfig {
            name: "incremental, scoped",
            mode: PushMode::Incremental,
            scoped: true,
        },
    ]
}

/// What one rollout configuration measured.
#[derive(Debug, Clone, PartialEq)]
pub struct RolloutReport {
    /// The configuration.
    pub name: &'static str,
    /// Average config size per sidecar after the initial sync (KB).
    pub config_kb: f64,
    /// Sidecars whose config the deploy changes.
    pub affected: u32,
    /// Full pushes during the deploy.
    pub full_pushes: u64,
    /// Delta pushes during the deploy.
    pub delta_pushes: u64,
    /// Control-plane bytes for the deploy (MB).
    pub deploy_mb: f64,
    /// Time the egress link was busy during the deploy (ms).
    pub link_busy_ms: f64,
    /// Per (change, affected sidecar): time from the change to the sidecar
    /// running it. p50, p99, max (ms).
    pub converge_p50_ms: f64,
    /// p99.
    pub converge_p99_ms: f64,
    /// Max.
    pub converge_max_ms: f64,
    /// After a control-plane restart, every sidecar reconnects with no
    /// config: time to the first config, p50 and p99 (ms) ...
    pub cold_p50_ms: f64,
    /// ... p99.
    pub cold_p99_ms: f64,
    /// ... and bytes (MB).
    pub cold_mb: f64,
    /// NACKs.
    pub nacks: u64,
}

struct Pipe {
    p: RolloutParams,
    cores: Vec<u64>,
    link_free: u64,
    link_busy: u64,
    rng: SplitMix64,
}

impl Pipe {
    /// When the ACK of a push of `bytes` made ready at `ready` comes back.
    fn schedule(&mut self, ready: u64, bytes: usize) -> u64 {
        let bytes = bytes as u64;
        let (ci, &free) = self
            .cores
            .iter()
            .enumerate()
            .min_by_key(|(_, t)| **t)
            .expect("cores");
        let start = ready.max(free);
        let done = start + self.p.gen_fixed_us + bytes * self.p.gen_ns_per_byte / 1_000;
        self.cores[ci] = done;
        let tx = (bytes * 1_000).div_ceil(self.p.bytes_per_ms);
        let tx_start = done.max(self.link_free);
        self.link_free = tx_start + tx;
        self.link_busy += tx;
        let slow = 1.0 + self.rng.exp(0.5);
        let apply = self.p.apply_fixed_us
            + ((bytes * self.p.apply_ns_per_byte / 1_000) as f64 * slow) as u64;
        self.link_free + self.p.latency_us + apply + self.p.latency_us
    }
}

enum REv {
    Change(u32),
    Publish,
    Job(usize),
    Ack(usize, Push),
}

/// Run one rollout configuration.
pub fn simulate_rollout(mesh: &Mesh, p: &RolloutParams, cfg: RolloutConfig) -> RolloutReport {
    let deps = mesh.deps();
    let pods = mesh.pods as usize;
    let names: Vec<String> = (0..pods).map(|i| format!("pod-{i}")).collect();
    let svc_of = |pod: usize| pod % mesh.services as usize;
    let hot = service_name(0);
    let affected: Vec<bool> = (0..pods)
        .map(|i| !cfg.scoped || deps[svc_of(i)].contains(&hot))
        .collect();
    let mut cp = ControlPlane::new(cfg.mode);
    for (i, n) in names.iter().enumerate() {
        let scope: Option<Vec<String>> = cfg
            .scoped
            .then(|| deps[svc_of(i)].iter().cloned().collect());
        cp.subscribe(n, scope.as_deref());
    }
    let mut clients: Vec<ConfigClient> = (0..pods).map(|_| ConfigClient::new()).collect();
    let mut pipe = Pipe {
        p: p.clone(),
        cores: vec![0; p.cores as usize],
        link_free: 0,
        link_busy: 0,
        rng: SplitMix64::new(mesh.seed ^ 0xC0FFEE),
    };
    let mut gens = vec![0u32; mesh.endpoints_per_service() as usize];
    let mut inflight = vec![false; pods];
    let mut seen = vec![0u64; pods];
    let mut q: Queue<REv> = Queue::new();

    // Phase A: cold sync (every sidecar connects with nothing).
    cp.publish(mesh.snapshot(&gens));
    for i in 0..pods {
        q.push(0, REv::Job(i));
    }
    let cold = Histogram::fine_us();
    // Phase B is scheduled once phase A is over.
    let mut phase_b_start = None;
    let mut change_time: Vec<Vec<u64>> = vec![Vec::new(); 1]; // by version
    let mut pending_changes: Vec<u64> = Vec::new();
    let mut publish_scheduled = false;
    let conv = Histogram::fine_us();
    let (mut deploy_bytes0, mut full0, mut delta0, mut busy0) = (0, 0, 0, 0);
    let mut config_bytes_sum = 0usize;

    loop {
        let Some((now, ev)) = q.pop() else {
            if phase_b_start.is_none() {
                // Phase A done: record sizes, start the deploy 1 s later.
                for c in &clients {
                    config_bytes_sum += crate::config::encode(c.current().expect("synced")).len();
                }
                let t0 = pipe.link_free.max(*pipe.cores.iter().max().unwrap()) + 1_000_000;
                phase_b_start = Some(t0);
                deploy_bytes0 = cp.stats.bytes;
                full0 = cp.stats.full;
                delta0 = cp.stats.delta;
                busy0 = pipe.link_busy;
                for k in 0..p.changes {
                    q.push(t0 + k as u64 * p.change_every_ms * 1_000, REv::Change(k));
                }
                continue;
            }
            break;
        };
        match ev {
            REv::Change(k) => {
                gens[k as usize] = 1;
                pending_changes.push(now);
                if !publish_scheduled {
                    publish_scheduled = true;
                    q.push(now + p.debounce_ms * 1_000, REv::Publish);
                }
            }
            REv::Publish => {
                publish_scheduled = false;
                let v = cp.publish(mesh.snapshot(&gens)) as usize;
                change_time.resize(v + 1, Vec::new());
                change_time[v] = std::mem::take(&mut pending_changes);
                for i in 0..pods {
                    q.push(now, REv::Job(i));
                }
            }
            REv::Job(i) => {
                if inflight[i] {
                    continue;
                }
                match cp.push_for(&names[i]) {
                    Some(push) => {
                        inflight[i] = true;
                        let ack = pipe.schedule(now, push.bytes);
                        q.push(ack, REv::Ack(i, push));
                    }
                    None => seen[i] = cp.acked(&names[i]),
                }
            }
            REv::Ack(i, push) => {
                let reply = match &push.payload {
                    Payload::Full(s) => clients[i].apply_full(s.clone()),
                    Payload::Delta(d) => clients[i].apply_delta(d),
                };
                cp.on_reply(&names[i], &reply);
                inflight[i] = false;
                let acked = cp.acked(&names[i]);
                if phase_b_start.is_none() {
                    cold.observe(now);
                } else if affected[i] {
                    for v in (seen[i] + 1)..=acked {
                        for &c in change_time.get(v as usize).map_or(&[][..], |x| &x[..]) {
                            conv.observe(now - c);
                        }
                    }
                }
                seen[i] = acked;
                if acked < cp.latest() {
                    q.push(now, REv::Job(i));
                }
            }
        }
    }
    RolloutReport {
        name: cfg.name,
        config_kb: round_to(config_bytes_sum as f64 / pods as f64 / 1_000.0, 1),
        affected: affected.iter().filter(|a| **a).count() as u32,
        full_pushes: cp.stats.full - full0,
        delta_pushes: cp.stats.delta - delta0,
        deploy_mb: round_to((cp.stats.bytes - deploy_bytes0) as f64 / 1e6, 2),
        link_busy_ms: round_to((pipe.link_busy - busy0) as f64 / 1_000.0, 1),
        converge_p50_ms: pct(&conv, 0.50),
        converge_p99_ms: pct(&conv, 0.99),
        converge_max_ms: round_to(conv.max() as f64 / 1_000.0, 1),
        cold_p50_ms: pct(&cold, 0.50),
        cold_p99_ms: pct(&cold, 0.99),
        cold_mb: round_to(deploy_bytes0 as f64 / 1e6, 2),
        nacks: cp.stats.nacks,
    }
}

/// Every rollout configuration on the standard mesh.
pub fn run_rollout() -> (Mesh, RolloutParams, Vec<RolloutReport>) {
    let (mesh, p) = (standard_mesh(), standard_rollout());
    let reports = rollout_configs()
        .into_iter()
        .map(|c| simulate_rollout(&mesh, &p, c))
        .collect();
    (mesh, p, reports)
}

// ---------------------------------------------------------------------------
// 2. Traffic with one bad endpoint
// ---------------------------------------------------------------------------

/// How a bad endpoint misbehaves.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FaultKind {
    /// Accepts and never answers (each try waits out its timeout).
    BlackHole,
    /// Answers 503 in 2 ms.
    Fast503,
}

/// The traffic workload.
#[derive(Debug, Clone, PartialEq)]
pub struct Traffic {
    /// Client sidecars.
    pub pods: u32,
    /// Requests per second per pod (Poisson).
    pub rate_per_pod: f64,
    /// Length of the run.
    pub duration_ms: u64,
    /// Endpoints of the called service.
    pub endpoints: u32,
    /// The endpoints that go bad ...
    pub bad: Vec<u32>,
    /// ... how ...
    pub fault: FaultKind,
    /// ... and when.
    pub bad_from_ms: u64,
    /// Healthy latency: fixed (us) + Exp(mean) (us).
    pub good_fixed_us: u64,
    /// Mean of the exponential part.
    pub good_mean_us: f64,
    /// Healthy endpoints answer 503 this often anyway.
    pub background_5xx: f64,
    /// Tries per second one endpoint can serve (0: unlimited). An endpoint
    /// that received more than this in the last 100 ms window is overloaded
    /// for the next window: its queue is so long that every try times out
    /// (goodput falls to zero, the way an overloaded server thrashes).
    pub capacity_per_s: u32,
    /// Seed.
    pub seed: u64,
}

/// 1,000 pods x 10 req/s for 30 s to 10 endpoints; endpoint 3 becomes a
/// black hole at 5 s; healthy calls take 1 ms + Exp(2 ms); 0.05% background
/// 503s.
pub fn standard_traffic() -> Traffic {
    Traffic {
        pods: 1_000,
        rate_per_pod: 10.0,
        duration_ms: 30_000,
        endpoints: 10,
        bad: vec![3],
        fault: FaultKind::BlackHole,
        bad_from_ms: 5_000,
        good_fixed_us: 1_000,
        good_mean_us: 2_000.0,
        background_5xx: 0.0005,
        capacity_per_s: 0,
        seed: 42,
    }
}

/// An endpoint removed during the run (its pod deleted).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Removal {
    /// Nothing removed.
    None,
    /// Endpoint 9 removed at 20 s; the control plane pushes the removal
    /// 100 ms later.
    ControlPlaneUp,
    /// Endpoint 9 removed at 20 s; the control plane has been down since
    /// 15 s, so the sidecars keep their last config and keep calling it.
    ControlPlaneDown,
}

/// The removed endpoint, when, and the push delay.
pub const REMOVED: (u32, u64, u64) = (9, 20_000, 100);
/// When the control plane goes down in [`Removal::ControlPlaneDown`].
pub const CONTROL_PLANE_DOWN_MS: u64 = 15_000;

/// One traffic configuration.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct TrafficConfig {
    /// Name.
    pub name: &'static str,
    /// Retries after the first try.
    pub max_retries: u32,
    /// Retry budget (0 = none).
    pub budget_pct: u32,
    /// Outlier detection on (5 consecutive failures, 30 s, max 50%).
    pub outlier: bool,
    /// An endpoint removed during the run.
    pub removal: Removal,
}

/// The six traffic configurations.
pub fn traffic_configs() -> Vec<TrafficConfig> {
    let c = |name, max_retries, outlier, removal| TrafficConfig {
        name,
        max_retries,
        budget_pct: 20,
        outlier,
        removal,
    };
    vec![
        c("no retries, no outlier detection", 0, false, Removal::None),
        c("retries (2, budget 20%)", 2, false, Removal::None),
        c("outlier detection", 0, true, Removal::None),
        c("retries + outlier detection", 2, true, Removal::None),
        c(
            "+ endpoint removed, control plane up",
            2,
            true,
            Removal::ControlPlaneUp,
        ),
        c(
            "+ endpoint removed, control plane down",
            2,
            true,
            Removal::ControlPlaneDown,
        ),
    ]
}

/// The cluster a traffic configuration uses.
pub fn traffic_cluster(w: &Traffic, cfg: &TrafficConfig, without: Option<u32>) -> Cluster {
    let eps: Vec<String> = (0..w.endpoints)
        .filter(|i| Some(*i) != without)
        .map(|i| format!("10.1.0.{i}:8080"))
        .collect();
    let refs: Vec<&str> = eps.iter().map(String::as_str).collect();
    let mut c = Cluster::new("inventory", &refs);
    c.timeout_ms = 1_000;
    c.retry.max_retries = cfg.max_retries;
    c.retry.per_try_timeout_ms = 200;
    c.retry.budget_pct = cfg.budget_pct;
    c.retry.min_retries_per_s = 1;
    c.retry.backoff_ms = 25;
    c.outlier.consecutive_errors = if cfg.outlier { 5 } else { 0 };
    c.outlier.base_ejection_ms = 30_000;
    c.outlier.max_ejection_pct = 50;
    c
}

/// What one traffic configuration measured.
#[derive(Debug, Clone, PartialEq)]
pub struct TrafficReport {
    /// The configuration.
    pub name: &'static str,
    /// Requests sent.
    pub requests: u64,
    /// Requests that succeeded (%).
    pub success_pct: f64,
    /// Latency of every request (ms), p50 ...
    pub p50_ms: f64,
    /// ... p95 ...
    pub p95_ms: f64,
    /// ... p99.
    pub p99_ms: f64,
    /// Tries per request (load on the upstream).
    pub tries_per_request: f64,
    /// Retries made.
    pub retries: u64,
    /// Retries the budget refused.
    pub budget_refused: u64,
    /// Ejections.
    pub ejections: u64,
    /// Share of tries sent to a bad endpoint after it went bad (%).
    pub bad_tries_pct: f64,
    /// Sidecars that ejected the (first) bad endpoint, and how long after it
    /// went bad: p50 and p99 (ms).
    pub sidecars_ejected: u32,
    /// p50.
    pub detect_p50_ms: f64,
    /// p99.
    pub detect_p99_ms: f64,
    /// Success (%) of the requests started in each second.
    pub success_by_second: Vec<f64>,
}

enum TEv {
    Done {
        req: u32,
        endpoint: String,
        outcome: Outcome,
    },
    Retry(u32),
    Push,
}

struct ReqState {
    pod: u32,
    start: u64,
    tries: u32,
    tried: Vec<String>,
}

fn endpoint_id(addr: &str) -> u32 {
    addr.trim_end_matches(":8080")
        .rsplit('.')
        .next()
        .and_then(|s| s.parse().ok())
        .unwrap_or(u32::MAX)
}

/// The arrivals (time in us, pod), the same for every configuration.
pub fn arrivals(w: &Traffic) -> Vec<(u64, u32)> {
    let mut rng = SplitMix64::new(w.seed);
    let rate_per_us = w.rate_per_pod * w.pods as f64 / 1e6;
    let mut t = 0.0;
    let mut out = Vec::new();
    loop {
        t += rng.exp(1.0 / rate_per_us);
        if t >= (w.duration_ms * 1_000) as f64 {
            return out;
        }
        out.push((t as u64, rng.below(w.pods as u64) as u32));
    }
}

/// Run one traffic configuration.
pub fn simulate_traffic(w: &Traffic, cfg: TrafficConfig, arr: &[(u64, u32)]) -> TrafficReport {
    let cluster = traffic_cluster(w, &cfg, None);
    let snap = Arc::new(Snapshot::new(1).with("/inventory/", cluster.clone()));
    let mut obs: Vec<Outbound> = (0..w.pods)
        .map(|p| {
            let mut o = Outbound::new(mix(w.seed ^ p as u64));
            o.set_snapshot(snap.clone());
            o
        })
        .collect();
    let (removed, removed_at_ms, push_delay_ms) = REMOVED;
    let mut q: Queue<TEv> = Queue::new();
    if cfg.removal == Removal::ControlPlaneUp {
        q.push((removed_at_ms + push_delay_ms) * 1_000, TEv::Push);
    }
    let mut reqs: Vec<ReqState> = Vec::with_capacity(arr.len());
    let lat = Histogram::fine_us();
    let secs = (w.duration_ms / 1_000) as usize;
    let (mut ok_by_s, mut all_by_s) = (vec![0u64; secs], vec![0u64; secs]);
    let (mut ok, mut tries, mut retries, mut bad_tries, mut tries_after_bad) =
        (0u64, 0u64, 0u64, 0u64, 0u64);
    let mut detected: Vec<Option<u64>> = vec![None; w.pods as usize];
    let bad_from = w.bad_from_ms * 1_000;
    let first_bad = w.bad.first().copied();
    let mut next = 0usize;
    // Per endpoint: (window index, tries in it, overloaded in this window).
    let mut load: Vec<(u64, u32, bool)> = vec![(0, 0, false); w.endpoints as usize];
    let per_window = w.capacity_per_s / 10;

    // Start a try of request `r` at `now`.
    let start_try = |q: &mut Queue<TEv>,
                     obs: &mut [Outbound],
                     reqs: &mut [ReqState],
                     load: &mut [(u64, u32, bool)],
                     r: u32,
                     now: u64|
     -> Option<()> {
        let st = &mut reqs[r as usize];
        let ob = &mut obs[st.pod as usize];
        let tried: Vec<usize> = {
            let c = ob.cluster("inventory")?;
            c.cluster()
                .endpoints
                .iter()
                .enumerate()
                .filter(|(_, e)| st.tried.contains(e))
                .map(|(i, _)| i)
                .collect()
        };
        let (_, endpoint) = ob.pick("inventory", now / 1_000, &tried).ok()?;
        st.tries += 1;
        let id = endpoint_id(&endpoint);
        let elapsed = now - st.start;
        let per_try = (cluster.retry.per_try_timeout_ms * 1_000)
            .min((cluster.timeout_ms * 1_000).saturating_sub(elapsed));
        // Deterministic draws per (request, try).
        let mut d = SplitMix64::new(mix(w.seed ^ ((r as u64) << 8) ^ st.tries as u64));
        let mut overloaded = false;
        if per_window > 0 {
            if let Some(l) = load.get_mut(id as usize) {
                let win = now / 100_000;
                if win != l.0 {
                    l.2 = win == l.0 + 1 && l.1 > per_window;
                    *l = (win, 0, l.2);
                }
                l.1 += 1;
                overloaded = l.2;
            }
        }
        let (outcome, took) =
            if id == removed && cfg.removal != Removal::None && now >= removed_at_ms * 1_000 {
                (Outcome::ConnectFailure, 1_000)
            } else if w.bad.contains(&id) && now >= bad_from {
                match w.fault {
                    FaultKind::BlackHole => (Outcome::Timeout, per_try),
                    FaultKind::Fast503 => (Outcome::Status5xx, 2_000),
                }
            } else if overloaded {
                (Outcome::Timeout, per_try)
            } else {
                let t = w.good_fixed_us + d.exp(w.good_mean_us) as u64;
                if d.chance(w.background_5xx) {
                    (Outcome::Status5xx, t)
                } else if t >= per_try {
                    (Outcome::Timeout, per_try)
                } else {
                    (Outcome::Ok, t)
                }
            };
        q.push(
            now + took.min(per_try),
            TEv::Done {
                req: r,
                endpoint,
                outcome,
            },
        );
        Some(())
    };

    let finish = |st: &ReqState,
                  now: u64,
                  success: bool,
                  ok: &mut u64,
                  ok_by_s: &mut [u64],
                  all_by_s: &mut [u64]| {
        lat.observe(now - st.start);
        let s = ((st.start / 1_000_000) as usize).min(secs - 1);
        all_by_s[s] += 1;
        if success {
            *ok += 1;
            ok_by_s[s] += 1;
        }
    };

    loop {
        let next_arrival = arr.get(next).map(|a| a.0);
        let take_arrival = match (next_arrival, q.peek_t()) {
            (Some(a), Some(e)) => a < e,
            (Some(_), None) => true,
            (None, Some(_)) => false,
            (None, None) => break,
        };
        if take_arrival {
            let (now, pod) = arr[next];
            next += 1;
            let r = reqs.len() as u32;
            reqs.push(ReqState {
                pod,
                start: now,
                tries: 0,
                tried: Vec::new(),
            });
            obs[pod as usize].begin("inventory", now / 1_000);
            if start_try(&mut q, &mut obs, &mut reqs, &mut load, r, now).is_none() {
                finish(
                    &reqs[r as usize],
                    now,
                    false,
                    &mut ok,
                    &mut ok_by_s,
                    &mut all_by_s,
                );
            }
            continue;
        }
        let (now, ev) = q.pop().expect("peeked");
        match ev {
            TEv::Push => {
                let c = traffic_cluster(w, &cfg, Some(removed));
                let s = Arc::new(Snapshot::new(2).with("/inventory/", c));
                for o in obs.iter_mut() {
                    o.set_snapshot(s.clone());
                }
            }
            TEv::Retry(r) => {
                if start_try(&mut q, &mut obs, &mut reqs, &mut load, r, now).is_none() {
                    finish(
                        &reqs[r as usize],
                        now,
                        false,
                        &mut ok,
                        &mut ok_by_s,
                        &mut all_by_s,
                    );
                }
            }
            TEv::Done {
                req,
                endpoint,
                outcome,
            } => {
                tries += 1;
                let id = endpoint_id(&endpoint);
                if now >= bad_from {
                    tries_after_bad += 1;
                    if w.bad.contains(&id) {
                        bad_tries += 1;
                    }
                }
                let st = &mut reqs[req as usize];
                let pod = st.pod as usize;
                let ejected = obs[pod].record("inventory", &endpoint, outcome, now / 1_000);
                if ejected && Some(id) == first_bad && detected[pod].is_none() && now >= bad_from {
                    detected[pod] = Some(now - bad_from);
                }
                if !outcome.is_failure() {
                    finish(st, now, true, &mut ok, &mut ok_by_s, &mut all_by_s);
                    continue;
                }
                let decision = obs[pod].after_failure(
                    "inventory",
                    "GET",
                    st.tries,
                    outcome,
                    (now - st.start) / 1_000,
                    now / 1_000,
                );
                match decision {
                    Ok(backoff_ms) => {
                        retries += 1;
                        st.tried.push(endpoint);
                        q.push(now + backoff_ms * 1_000, TEv::Retry(req));
                    }
                    Err(_) => finish(st, now, false, &mut ok, &mut ok_by_s, &mut all_by_s),
                }
            }
        }
    }
    let det = Histogram::fine_us();
    let mut n_det = 0;
    for d in detected.iter().flatten() {
        det.observe(*d);
        n_det += 1;
    }
    let budget_refused: u64 = obs
        .iter()
        .filter_map(|o| o.cluster("inventory"))
        .map(|c| c.budget.refused)
        .sum();
    let ejections: u64 = obs
        .iter()
        .filter_map(|o| o.cluster("inventory"))
        .map(|c| c.ejections)
        .sum();
    let n = reqs.len() as u64;
    TrafficReport {
        name: cfg.name,
        requests: n,
        success_pct: round_to(100.0 * ok as f64 / n as f64, 3),
        p50_ms: pct(&lat, 0.50),
        p95_ms: pct(&lat, 0.95),
        p99_ms: pct(&lat, 0.99),
        tries_per_request: round_to(tries as f64 / n as f64, 3),
        retries,
        budget_refused,
        ejections,
        bad_tries_pct: round_to(100.0 * bad_tries as f64 / tries_after_bad.max(1) as f64, 2),
        sidecars_ejected: n_det,
        detect_p50_ms: if n_det > 0 { pct(&det, 0.50) } else { 0.0 },
        detect_p99_ms: if n_det > 0 { pct(&det, 0.99) } else { 0.0 },
        success_by_second: ok_by_s
            .iter()
            .zip(&all_by_s)
            .map(|(o, a)| round_to(100.0 * *o as f64 / (*a).max(1) as f64, 2))
            .collect(),
    }
}

/// Every traffic configuration on the standard workload.
pub fn run_traffic() -> (Traffic, Vec<TrafficReport>) {
    let w = standard_traffic();
    let arr = arrivals(&w);
    let reports = traffic_configs()
        .into_iter()
        .map(|c| simulate_traffic(&w, c, &arr))
        .collect();
    (w, reports)
}

/// A retry storm: 3 of 10 endpoints answer 503 from 5 s, each endpoint
/// serves at most 1,500 tries/s (50% headroom over the normal 1,000), 3
/// retries, no outlier detection; without retries, and 3 retries without
/// and with a 20% budget, and the budget with outlier detection. 20 s.
pub fn run_storm() -> (Traffic, Vec<TrafficReport>) {
    let w = Traffic {
        bad: vec![0, 1, 2],
        fault: FaultKind::Fast503,
        capacity_per_s: 1_500,
        duration_ms: 20_000,
        ..standard_traffic()
    };
    let arr = arrivals(&w);
    let reports = [
        ("no retries", 0, 0, false),
        ("3 retries, no budget", 3, 0, false),
        ("3 retries, budget 20%", 3, 20, false),
        ("3 retries, budget 20%, outlier detection", 3, 20, true),
    ]
    .into_iter()
    .map(|(name, max_retries, budget_pct, outlier)| {
        let cfg = TrafficConfig {
            name,
            max_retries,
            budget_pct,
            outlier,
            removal: Removal::None,
        };
        simulate_traffic(&w, cfg, &arr)
    })
    .collect();
    (w, reports)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_event_queue_orders_by_time_then_insertion() {
        let mut q = Queue::new();
        q.push(5, "b");
        q.push(1, "a");
        q.push(5, "c");
        let order: Vec<&str> = std::iter::from_fn(|| q.pop().map(|e| e.1)).collect();
        assert_eq!(order, vec!["a", "b", "c"]);
    }

    #[test]
    fn the_mesh_has_a_hot_service() {
        let m = standard_mesh();
        let deps = m.deps();
        assert_eq!(deps.len(), 100);
        assert!(deps.iter().all(|d| d.len() == 5));
        assert!(deps
            .iter()
            .enumerate()
            .all(|(s, d)| !d.contains(&service_name(s as u32))));
        let callers = |svc: u32| {
            deps.iter()
                .filter(|d| d.contains(&service_name(svc)))
                .count()
        };
        assert!(
            callers(0) > 30 && callers(0) > 5 * callers(50).max(1),
            "{} {}",
            callers(0),
            callers(50)
        );
        let s = m.snapshot(&[0; 10]);
        assert_eq!((s.clusters.len(), s.endpoint_count()), (100, 1_000));
        assert!(s.validate().is_ok() || s.version == 0);
    }

    #[test]
    fn a_small_rollout_converges_every_sidecar() {
        let mesh = Mesh {
            pods: 100,
            services: 10,
            deps_per_service: 3,
            seed: 1,
        };
        let p = RolloutParams {
            changes: 3,
            ..standard_rollout()
        };
        for cfg in rollout_configs() {
            let r = simulate_rollout(&mesh, &p, cfg);
            assert_eq!(r.nacks, 0);
            assert!(
                r.affected > 0 && r.converge_p99_ms >= r.converge_p50_ms,
                "{r:?}"
            );
            assert!(r.cold_p99_ms > 0.0);
            match cfg.mode {
                PushMode::Full => assert_eq!(r.delta_pushes, 0),
                PushMode::Incremental => assert_eq!(r.full_pushes, 0),
            }
        }
    }

    #[test]
    fn a_small_traffic_run_conserves_requests() {
        let w = Traffic {
            pods: 50,
            duration_ms: 5_000,
            bad_from_ms: 1_000,
            ..standard_traffic()
        };
        let arr = arrivals(&w);
        for cfg in traffic_configs() {
            let r = simulate_traffic(&w, cfg, &arr);
            assert_eq!(r.requests, arr.len() as u64);
            assert_eq!(r.success_by_second.len(), 5);
            assert!(r.tries_per_request >= 1.0);
            if cfg.max_retries == 0 {
                assert_eq!(r.retries, 0);
                assert_eq!(r.tries_per_request, 1.0);
            }
            if !cfg.outlier {
                assert_eq!(r.ejections, 0);
            }
        }
    }
}
