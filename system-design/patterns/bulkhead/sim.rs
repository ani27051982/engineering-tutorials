//! The `make load-test` simulation: a fleet of gateway workers on a virtual
//! clock, calling three dependencies for 100 tenants, while one dependency
//! turns slow and one tenant floods the fleet.
//!
//! The model (all times in virtual microseconds, every random draw from a
//! seeded [`SplitMix64`], so every number is reproducible):
//!
//! * **Traffic.** 99 ordinary tenants send Poisson traffic at a steady rate;
//!   one noisy tenant adds a flood for part of the run. Each request calls
//!   one of three dependencies (A, B, C). The arrival sequence, each
//!   request's tenant, dependency and service-time draw are generated once
//!   and are the same for every configuration, so configurations differ
//!   only in how they isolate.
//! * **Workers.** `workers` gateway processes, each with `threads` request
//!   threads. A request holds a thread for the whole dependency call. The
//!   client gives up after `timeout_ms`; a fast rejection is retried once on
//!   another worker the request may use.
//! * **Dependencies.** Each dependency has a fixed number of servers and a
//!   FIFO queue (a G/G/c queue), so latency grows when more calls are in
//!   flight than it has servers. A call abandoned by its caller still
//!   occupies a server until it finishes (wasted work, as in real life).
//! * **Isolation**, per worker ([`Isolation`]): one shared pool with a long
//!   queue (no bulkhead); a fixed pool per dependency sized with Little's
//!   law and Erlang B ([`fixed_limits`]); or an adaptive gradient limit per
//!   dependency that may shrink, but not grow above that fixed size.
//! * **Routing** ([`Routing`]): any worker, or the tenant's shuffle shard
//!   (the less busy of its workers first).
//!
//! It drives the real [`Bulkhead`], [`GradientLimit`], [`TenantLimiter`]
//! and [`ShuffleSharder`], and feeds latencies to the same [`Histogram`]
//! the HTTP gateway uses.
//!
//! [`simulate_pool`] (one pool, Poisson arrivals: Little's law and Erlang B
//! checked by simulation) and [`simulate_limiter`] (fixed vs AIMD vs
//! gradient in front of one dependency) are smaller simulations for the
//! worked examples.
//!
//! Author: Animesh Kumar Dubey

use crate::bulkhead::{Admit, Bulkhead, Reason, Sample, TenantLimiter};
use crate::limit::{size_for_blocking, AimdLimit, FixedLimit, GradientLimit, Limit};
use crate::metrics::Histogram;
use crate::rng::SplitMix64;
use crate::shard::ShuffleSharder;
use std::cmp::Reverse;
use std::collections::BinaryHeap;

/// One downstream dependency.
#[derive(Debug, Clone)]
pub struct DepModel {
    /// Name used in reports.
    pub name: &'static str,
    /// Calls it can serve at once.
    pub servers: usize,
    /// Mean service time in ms when healthy.
    pub mean_ms: f64,
}

/// The modelled workload and fleet.
#[derive(Debug, Clone)]
pub struct Workload {
    /// Length of the run.
    pub duration_ms: u64,
    /// Tenants, including the noisy one.
    pub tenants: usize,
    /// Requests per second of each ordinary tenant.
    pub tenant_rate: f64,
    /// Index of the noisy tenant.
    pub noisy_tenant: usize,
    /// Extra requests per second the noisy tenant sends during its flood.
    pub noisy_rate: f64,
    /// Flood window start.
    pub noisy_from_ms: u64,
    /// Flood window end.
    pub noisy_to_ms: u64,
    /// Share of requests calling A, B and C.
    pub mix: [f64; 3],
    /// The three dependencies.
    pub deps: [DepModel; 3],
    /// Which dependency turns slow.
    pub slow_dep: usize,
    /// Its mean latency while slow.
    pub slow_mean_ms: f64,
    /// Slow window start.
    pub slow_from_ms: u64,
    /// Slow window end.
    pub slow_to_ms: u64,
    /// Client deadline per request.
    pub timeout_ms: u64,
    /// Gateway workers.
    pub workers: usize,
    /// Request threads per worker.
    pub threads: usize,
    /// Seed for arrivals and service times.
    pub seed: u64,
}

/// The `make load-test` workload: 20 s, 100 tenants at 10 req/s each, a
/// noisy tenant adding 5,000 req/s from 5 s to 15 s, dependency C slow
/// (2 s) over the same window, 8 workers.
pub fn standard_workload() -> Workload {
    let deps = [
        DepModel {
            name: "A",
            servers: 48,
            mean_ms: 20.0,
        },
        DepModel {
            name: "B",
            servers: 64,
            mean_ms: 30.0,
        },
        DepModel {
            name: "C",
            servers: 32,
            mean_ms: 25.0,
        },
    ];
    let mut w = Workload {
        duration_ms: 20_000,
        tenants: 100,
        tenant_rate: 10.0,
        noisy_tenant: 0,
        noisy_rate: 5_000.0,
        noisy_from_ms: 5_000,
        noisy_to_ms: 15_000,
        mix: [0.45, 0.45, 0.10],
        deps,
        slow_dep: 2,
        slow_mean_ms: 2_000.0,
        slow_from_ms: 5_000,
        slow_to_ms: 15_000,
        timeout_ms: 1_000,
        workers: 8,
        threads: 0,
        seed: 42,
    };
    w.threads = fixed_limits(&w, PLANNED_PEAK, PLANNED_BLOCKING)
        .iter()
        .sum();
    w
}

/// The fixed pools are sized for this multiple of the normal per-worker
/// rate...
pub const PLANNED_PEAK: f64 = 4.0;
/// ...rejecting at most this fraction of calls (Erlang B).
pub const PLANNED_BLOCKING: f64 = 0.001;

/// Fixed per-dependency pool sizes for one worker: Little's law gives the
/// offered load in erlangs at `peak` times the normal rate (ordinary tenants
/// only, healthy latency), and Erlang B the smallest pool that rejects at
/// most `blocking` of it.
pub fn fixed_limits(w: &Workload, peak: f64, blocking: f64) -> [usize; 3] {
    let per_worker = w.tenant_rate * (w.tenants - 1) as f64 / w.workers as f64;
    std::array::from_fn(|d| {
        let erlangs = crate::limit::littles_law(per_worker * w.mix[d] * peak, w.deps[d].mean_ms);
        size_for_blocking(erlangs, blocking)
    })
}

/// How each worker isolates its calls.
#[derive(Debug, Clone)]
pub enum Isolation {
    /// One pool of `threads` for every dependency, with a long queue (the
    /// default thread pool of many frameworks).
    None {
        /// Queue bound.
        queue: usize,
    },
    /// A fixed pool per dependency.
    Fixed {
        /// Pool sizes for A, B, C.
        limits: [usize; 3],
        /// Queue bound per pool.
        queue: usize,
    },
    /// A gradient limit per dependency, no queue. Each limit has its own
    /// maximum, and `threads` caps the calls of the whole worker. Keep the
    /// maxima's sum within `threads`: a limit that may climb to the whole
    /// thread count is no bulkhead, because the pool that climbs first can
    /// take every thread when its dependency turns slow.
    Adaptive {
        /// Starting limit (cut to the pool's maximum).
        initial: usize,
        /// Largest limit for A, B, C.
        max: [usize; 3],
    },
}

/// Which workers a tenant may use.
#[derive(Debug, Clone)]
pub enum Routing {
    /// Any worker (random first pick, retry on another).
    AnyWorker,
    /// The tenant's shuffle shard of `k` workers.
    Shuffle {
        /// Workers per shard.
        k: usize,
        /// Shard seed.
        seed: u64,
    },
}

/// One configuration of the simulation.
#[derive(Debug, Clone)]
pub struct SimConfig {
    /// Name in reports.
    pub name: String,
    /// Per-worker isolation.
    pub isolation: Isolation,
    /// Tenant routing.
    pub routing: Routing,
    /// Optional per-tenant cap: share of each pool one tenant may hold.
    pub tenant_share: Option<f64>,
}

/// The four configurations of `make load-test`. The adaptive limits may not
/// grow above the fixed sizes, whose sum is the worker's thread count.
pub fn standard_configs(w: &Workload) -> Vec<SimConfig> {
    let limits = fixed_limits(w, PLANNED_PEAK, PLANNED_BLOCKING);
    vec![
        SimConfig {
            name: "no bulkhead".into(),
            isolation: Isolation::None { queue: 10_000 },
            routing: Routing::AnyWorker,
            tenant_share: None,
        },
        SimConfig {
            name: "fixed per dependency".into(),
            isolation: Isolation::Fixed { limits, queue: 4 },
            routing: Routing::AnyWorker,
            tenant_share: None,
        },
        SimConfig {
            name: "adaptive (gradient)".into(),
            isolation: Isolation::Adaptive {
                initial: 10,
                max: limits,
            },
            routing: Routing::AnyWorker,
            tenant_share: None,
        },
        SimConfig {
            name: "adaptive + shuffle shards".into(),
            isolation: Isolation::Adaptive {
                initial: 10,
                max: limits,
            },
            routing: Routing::Shuffle { k: 2, seed: 7 },
            tenant_share: None,
        },
    ]
}

/// What one configuration measured.
#[derive(Debug, Clone, PartialEq)]
pub struct SimReport {
    /// Configuration name.
    pub name: String,
    /// Requests sent (all tenants, all dependencies).
    pub requests: u64,
    /// Healthy-path requests: ordinary tenants calling A or B.
    pub healthy_requests: u64,
    /// Of those, answered in time.
    pub healthy_ok: u64,
    /// Healthy-path success, percent (two decimals).
    pub healthy_success_pct: f64,
    /// Healthy-path latency of successful calls, microseconds.
    pub p50_us: u64,
    /// 95th percentile.
    pub p95_us: u64,
    /// 99th percentile.
    pub p99_us: u64,
    /// Requests that failed fast (every attempt rejected by a bulkhead).
    pub rejected: u64,
    /// Rejections by reason, over every attempt: full, tenant_cap,
    /// queue_timeout, threads.
    pub rejected_attempts: [u64; 4],
    /// Requests that ran out of time (in a queue or in a call).
    pub timeouts: u64,
    /// Second attempts after a rejection.
    pub retries: u64,
    /// Ordinary tenants whose healthy-path success fell below 99%.
    pub tenants_affected: usize,
    /// Success of the noisy tenant's own requests, percent.
    pub noisy_success_pct: f64,
    /// Success of the ordinary tenants' calls to the slow dependency, percent.
    pub slow_dep_success_pct: f64,
    /// The same per second of the run, percent (one decimal).
    pub slow_dep_timeline: Vec<f64>,
    /// Healthy-path success per second of the run, percent (one decimal).
    pub timeline: Vec<f64>,
    /// Worker 0's limit for A, B and C every 500 ms.
    pub limits_w0: Vec<[usize; 3]>,
}

#[derive(Debug, Clone, Copy)]
struct Spec {
    t_us: u64,
    tenant: u32,
    dep: u8,
    factor: f64,
}

/// Generate the request sequence of a workload (same for every config).
fn requests(w: &Workload) -> Vec<Spec> {
    let mut rng = SplitMix64::new(w.seed);
    let end = w.duration_ms * 1000;
    let mut out = Vec::new();
    let ordinary = (w.tenants - 1) as f64;
    let mut gen = |rate: f64, from_us: u64, to_us: u64, noisy: bool, out: &mut Vec<Spec>| {
        let mut t = from_us as f64;
        loop {
            t += rng.exp(1e6 / rate);
            if t >= to_us as f64 {
                break;
            }
            let tenant = if noisy {
                w.noisy_tenant as u32
            } else {
                let mut x = rng.below(ordinary as u64) as u32;
                if x as usize >= w.noisy_tenant {
                    x += 1;
                }
                x
            };
            let u = rng.next_f64();
            let dep = if u < w.mix[0] {
                0
            } else if u < w.mix[0] + w.mix[1] {
                1
            } else {
                2
            };
            // Service time = mean * (0.5 + 0.5 * Exp(1)): mean 1, p99 about 2.8.
            let factor = 0.5 + 0.5 * rng.exp(1.0);
            out.push(Spec {
                t_us: t as u64,
                tenant,
                dep,
                factor,
            });
        }
    };
    gen(w.tenant_rate * ordinary, 0, end, false, &mut out);
    gen(
        w.noisy_rate,
        w.noisy_from_ms * 1000,
        w.noisy_to_ms * 1000,
        true,
        &mut out,
    );
    out.sort_by_key(|s| (s.t_us, s.tenant));
    out
}

/// A dependency as `servers` FIFO servers: the time each is next free.
struct DepServers(BinaryHeap<Reverse<u64>>);

impl DepServers {
    fn new(n: usize) -> Self {
        DepServers((0..n).map(|_| Reverse(0)).collect())
    }
    /// Start a call of `service_us` at `now`; returns when it finishes.
    fn call(&mut self, now: u64, service_us: u64) -> u64 {
        let Reverse(free) = self.0.pop().expect("servers");
        let finish = free.max(now) + service_us;
        self.0.push(Reverse(finish));
        finish
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
enum Outcome {
    Pending,
    Ok(u64),
    Rejected,
    Timeout,
}

struct WorkerState {
    pools: Vec<Bulkhead<usize>>,
    tenants: Vec<TenantLimiter<u32>>,
    threads: usize,
}

/// A call ending: (time, sequence for ties, worker, pool, request, dropped).
type Event = (u64, u64, usize, usize, usize, bool);

struct Fleet<'a> {
    w: &'a Workload,
    cfg: &'a SimConfig,
    specs: &'a [Spec],
    workers: Vec<WorkerState>,
    deps: Vec<DepServers>,
    shards: Vec<Vec<usize>>,
    outcome: Vec<Outcome>,
    heap: BinaryHeap<Reverse<Event>>,
    seq: u64,
    rng: SplitMix64,
    rejected_attempts: [u64; 4],
    retries: u64,
    started: Vec<u64>,
}

fn reason_index(r: Reason) -> usize {
    match r {
        Reason::Full => 0,
        Reason::TenantCap => 1,
        Reason::QueueTimeout => 2,
        Reason::Threads => 3,
    }
}

impl<'a> Fleet<'a> {
    fn pool_of(&self, dep: u8) -> usize {
        match self.cfg.isolation {
            Isolation::None { .. } => 0,
            _ => dep as usize,
        }
    }

    fn deadline(&self, r: usize) -> u64 {
        self.specs[r].t_us + self.w.timeout_ms * 1000
    }

    fn load(&self, wk: usize) -> usize {
        let ws = &self.workers[wk];
        ws.threads + ws.pools.iter().map(|p| p.queued()).sum::<usize>()
    }

    /// Workers request `r` may try, best first.
    fn candidates(&mut self, r: usize) -> Vec<usize> {
        let n = self.w.workers;
        match &self.cfg.routing {
            Routing::AnyWorker => {
                let first = self.rng.below(n as u64) as usize;
                let second = (first + 1 + self.rng.below(n as u64 - 1) as usize) % n;
                vec![first, second]
            }
            Routing::Shuffle { .. } => {
                let shard = &self.shards[self.specs[r].tenant as usize];
                let k = shard.len();
                let start = self.rng.below(k as u64) as usize;
                let mut c: Vec<usize> = (0..k).map(|i| shard[(start + i) % k]).collect();
                // Stable sort: ties keep the random rotation.
                c.sort_by_key(|wk| self.load(*wk));
                c.truncate(2);
                c
            }
        }
    }

    fn admit(&mut self, wk: usize, r: usize, now: u64) -> Result<(), Reason> {
        let spec = self.specs[r];
        let p = self.pool_of(spec.dep);
        if let Isolation::Adaptive { .. } = self.cfg.isolation {
            // A call its own pool would refuse anyway counts as `full`, so
            // `threads` counts only calls a pool had room for.
            let ws = &self.workers[wk];
            if ws.threads >= self.w.threads && !ws.pools[p].is_saturated() {
                return Err(Reason::Threads);
            }
        }
        if self.cfg.tenant_share.is_some() {
            let limit = self.workers[wk].pools[p].limit();
            if !self.workers[wk].tenants[p].try_enter(&spec.tenant, limit) {
                return Err(Reason::TenantCap);
            }
        }
        match self.workers[wk].pools[p].try_acquire(r) {
            Admit::Run(r) => {
                self.start(wk, p, r, now);
                Ok(())
            }
            Admit::Queued => Ok(()),
            Admit::Rejected(_, reason) => {
                if self.cfg.tenant_share.is_some() {
                    self.workers[wk].tenants[p].leave(&spec.tenant);
                }
                Err(reason)
            }
        }
    }

    fn start(&mut self, wk: usize, p: usize, r: usize, now: u64) {
        let spec = self.specs[r];
        let d = spec.dep as usize;
        let slow = d == self.w.slow_dep
            && now >= self.w.slow_from_ms * 1000
            && now < self.w.slow_to_ms * 1000;
        let mean = if slow {
            self.w.slow_mean_ms
        } else {
            self.w.deps[d].mean_ms
        };
        let service = (mean * 1000.0 * spec.factor) as u64;
        let finish = self.deps[d].call(now, service.max(1));
        let deadline = self.deadline(r);
        let (at, dropped) = if finish > deadline {
            (deadline, true)
        } else {
            (finish, false)
        };
        self.workers[wk].threads += 1;
        self.seq += 1;
        self.heap.push(Reverse((at, self.seq, wk, p, r, dropped)));
        // When the call started, for the RTT sample.
        self.started[r] = now;
    }

    fn finish(&mut self, now: u64, wk: usize, p: usize, r: usize, dropped: bool) {
        let tenant = self.specs[r].tenant;
        self.workers[wk].threads -= 1;
        if self.cfg.tenant_share.is_some() {
            self.workers[wk].tenants[p].leave(&tenant);
        }
        self.outcome[r] = if dropped {
            Outcome::Timeout
        } else {
            Outcome::Ok(now - self.specs[r].t_us)
        };
        let sample = Sample {
            rtt_us: now - self.started[r],
            dropped,
        };
        let specs = self.specs;
        let timeout = self.w.timeout_ms * 1000;
        let (run, dead) = self.workers[wk].pools[p]
            .release_where(Some(sample), |q| specs[*q].t_us + timeout > now);
        for q in dead {
            self.outcome[q] = Outcome::Timeout;
            if self.cfg.tenant_share.is_some() {
                self.workers[wk].tenants[p].leave(&specs[q].tenant);
            }
        }
        for q in run {
            self.start(wk, p, q, now);
        }
    }
}

/// Run one configuration.
pub fn simulate(w: &Workload, cfg: &SimConfig) -> SimReport {
    let specs = requests(w);
    simulate_specs(w, cfg, &specs)
}

fn simulate_specs(w: &Workload, cfg: &SimConfig, specs: &[Spec]) -> SimReport {
    let workers = (0..w.workers)
        .map(|_| {
            let pools: Vec<Bulkhead<usize>> = match &cfg.isolation {
                Isolation::None { queue } => {
                    vec![Bulkhead::new(
                        "all",
                        Box::new(FixedLimit(w.threads)),
                        *queue,
                    )]
                }
                Isolation::Fixed { limits, queue } => (0..3)
                    .map(|d| Bulkhead::new(w.deps[d].name, Box::new(FixedLimit(limits[d])), *queue))
                    .collect(),
                Isolation::Adaptive { initial, max } => (0..3)
                    .map(|d| {
                        Bulkhead::new(
                            w.deps[d].name,
                            Box::new(GradientLimit::new(*initial, 1, max[d], w.timeout_ms * 1000)),
                            0,
                        )
                    })
                    .collect(),
            };
            let n = pools.len();
            WorkerState {
                pools,
                tenants: (0..n)
                    .map(|_| TenantLimiter::new(cfg.tenant_share.unwrap_or(1.0)))
                    .collect(),
                threads: 0,
            }
        })
        .collect();
    let shards = match &cfg.routing {
        Routing::AnyWorker => Vec::new(),
        Routing::Shuffle { k, seed } => {
            let s = ShuffleSharder::new(w.workers, *k, *seed);
            (0..w.tenants)
                .map(|t| s.shard(&format!("tenant-{t}")))
                .collect()
        }
    };
    let mut f = Fleet {
        w,
        cfg,
        specs,
        workers,
        deps: w.deps.iter().map(|d| DepServers::new(d.servers)).collect(),
        shards,
        outcome: vec![Outcome::Pending; specs.len()],
        heap: BinaryHeap::new(),
        seq: 0,
        rng: SplitMix64::new(w.seed ^ 0x5EED),
        rejected_attempts: [0; 4],
        retries: 0,
        started: vec![0; specs.len()],
    };
    let mut limits_w0 = Vec::new();
    let mut next_sample = 0u64;
    let mut i = 0;
    loop {
        let next_arrival = specs.get(i).map(|s| s.t_us);
        let next_finish = f.heap.peek().map(|Reverse(e)| e.0);
        let take_finish = match (next_arrival, next_finish) {
            (None, None) => break,
            (Some(a), Some(fin)) => fin <= a,
            (None, Some(_)) => true,
            (Some(_), None) => false,
        };
        if take_finish {
            let Reverse((at, _, wk, p, r, dropped)) = f.heap.pop().unwrap();
            f.finish(at, wk, p, r, dropped);
            continue;
        }
        let r = i;
        i += 1;
        let now = specs[r].t_us;
        while now >= next_sample {
            let ps = &f.workers[0].pools;
            limits_w0.push(if ps.len() == 3 {
                [ps[0].limit(), ps[1].limit(), ps[2].limit()]
            } else {
                [ps[0].limit(); 3]
            });
            next_sample += 500_000;
        }
        let cands = f.candidates(r);
        let mut done = false;
        for (attempt, wk) in cands.into_iter().enumerate() {
            if attempt > 0 {
                f.retries += 1;
            }
            match f.admit(wk, r, now) {
                Ok(()) => {
                    done = true;
                    break;
                }
                Err(reason) => f.rejected_attempts[reason_index(reason)] += 1,
            }
        }
        if !done {
            f.outcome[r] = Outcome::Rejected;
        }
    }
    // Anything still queued never got a permit: a timeout.
    for ws in &mut f.workers {
        for p in &mut ws.pools {
            for q in p.drain_queue() {
                f.outcome[q] = Outcome::Timeout;
            }
        }
    }
    report(
        w,
        cfg,
        specs,
        &f.outcome,
        f.rejected_attempts,
        f.retries,
        limits_w0,
    )
}

fn report(
    w: &Workload,
    cfg: &SimConfig,
    specs: &[Spec],
    outcome: &[Outcome],
    rejected_attempts: [u64; 4],
    retries: u64,
    limits_w0: Vec<[usize; 3]>,
) -> SimReport {
    let hist = Histogram::fine_us();
    let secs = (w.duration_ms / 1000) as usize;
    let mut per_sec = vec![(0u64, 0u64); secs];
    let mut slow_per_sec = vec![(0u64, 0u64); secs];
    let mut per_tenant = vec![(0u64, 0u64); w.tenants];
    let (mut healthy, mut healthy_ok, mut rejected, mut timeouts) = (0u64, 0u64, 0u64, 0u64);
    let (mut noisy, mut noisy_ok, mut slow, mut slow_ok) = (0u64, 0u64, 0u64, 0u64);
    for (s, o) in specs.iter().zip(outcome) {
        let ok = matches!(o, Outcome::Ok(_));
        match o {
            Outcome::Rejected => rejected += 1,
            Outcome::Timeout => timeouts += 1,
            Outcome::Pending => panic!("request never finished"),
            Outcome::Ok(_) => {}
        }
        if s.tenant as usize == w.noisy_tenant {
            noisy += 1;
            noisy_ok += ok as u64;
            continue;
        }
        let sec = ((s.t_us / 1_000_000) as usize).min(secs - 1);
        if s.dep as usize == w.slow_dep {
            slow += 1;
            slow_ok += ok as u64;
            slow_per_sec[sec].0 += 1;
            slow_per_sec[sec].1 += ok as u64;
            continue;
        }
        healthy += 1;
        per_sec[sec].0 += 1;
        per_tenant[s.tenant as usize].0 += 1;
        if let Outcome::Ok(lat) = o {
            healthy_ok += 1;
            per_sec[sec].1 += 1;
            per_tenant[s.tenant as usize].1 += 1;
            hist.observe(*lat);
        }
    }
    let pct = |a: u64, b: u64, places: i32| {
        if b == 0 {
            100.0
        } else {
            crate::rng::round_to(100.0 * a as f64 / b as f64, places)
        }
    };
    let tenants_affected = per_tenant
        .iter()
        .enumerate()
        .filter(|(t, (n, ok))| *t != w.noisy_tenant && *n > 0 && (*ok as f64) < 0.99 * *n as f64)
        .count();
    let (p50, p95, p99) = hist.percentiles();
    SimReport {
        name: cfg.name.clone(),
        requests: specs.len() as u64,
        healthy_requests: healthy,
        healthy_ok,
        healthy_success_pct: pct(healthy_ok, healthy, 2),
        p50_us: p50,
        p95_us: p95,
        p99_us: p99,
        rejected,
        rejected_attempts,
        timeouts,
        retries,
        tenants_affected,
        noisy_success_pct: pct(noisy_ok, noisy, 2),
        slow_dep_success_pct: pct(slow_ok, slow, 2),
        slow_dep_timeline: slow_per_sec.iter().map(|(n, ok)| pct(*ok, *n, 1)).collect(),
        timeline: per_sec.iter().map(|(n, ok)| pct(*ok, *n, 1)).collect(),
        limits_w0,
    }
}

/// Run every standard configuration on the standard workload (the request
/// sequence is generated once).
pub fn run_standard() -> (Workload, Vec<SimReport>) {
    let w = standard_workload();
    let specs = requests(&w);
    let reports = standard_configs(&w)
        .iter()
        .map(|c| simulate_specs(&w, c, &specs))
        .collect();
    (w, reports)
}

/// What [`simulate_pool`] measured.
#[derive(Debug, Clone, PartialEq)]
pub struct PoolRun {
    /// Calls offered.
    pub offered: u64,
    /// Calls rejected (pool full).
    pub rejected: u64,
    /// Rejected fraction.
    pub blocking: f64,
    /// Time-averaged calls in flight.
    pub mean_in_flight: f64,
    /// Little's law on the admitted calls: admitted rate x mean latency.
    pub littles_law: f64,
}

/// One pool of `slots` (no queue) with Poisson arrivals at `rate_per_s`
/// and exponential latency of mean `mean_ms`, for `duration_ms`.
pub fn simulate_pool(
    rate_per_s: f64,
    mean_ms: f64,
    slots: usize,
    duration_ms: u64,
    seed: u64,
) -> PoolRun {
    let mut rng = SplitMix64::new(seed);
    let mut pool: Bulkhead<()> = Bulkhead::new("pool", Box::new(FixedLimit(slots)), 0);
    let mut heap: BinaryHeap<Reverse<u64>> = BinaryHeap::new();
    let end = duration_ms as f64 * 1000.0;
    let (mut t, mut last, mut area) = (0.0f64, 0.0f64, 0.0f64);
    let (mut offered, mut rejected, mut busy_us) = (0u64, 0u64, 0f64);
    loop {
        t += rng.exp(1e6 / rate_per_s);
        if t >= end {
            break;
        }
        while let Some(Reverse(fin)) = heap.peek().copied() {
            if fin as f64 > t {
                break;
            }
            heap.pop();
            area += pool.in_flight() as f64 * (fin as f64 - last);
            last = fin as f64;
            pool.release(None);
        }
        area += pool.in_flight() as f64 * (t - last);
        last = t;
        offered += 1;
        match pool.try_acquire(()) {
            Admit::Run(()) => {
                let s = rng.exp(mean_ms * 1000.0);
                busy_us += s;
                heap.push(Reverse((t + s) as u64));
            }
            _ => rejected += 1,
        }
    }
    let admitted = offered - rejected;
    PoolRun {
        offered,
        rejected,
        blocking: rejected as f64 / offered.max(1) as f64,
        mean_in_flight: area / last.max(1.0),
        littles_law: admitted as f64 / (end / 1e6) * (busy_us / admitted.max(1) as f64 / 1e6),
    }
}

/// One phase of [`simulate_limiter`].
#[derive(Debug, Clone)]
pub struct Phase {
    /// Name in reports.
    pub name: &'static str,
    /// Phase length.
    pub ms: u64,
    /// Offered calls per second.
    pub rate_per_s: f64,
    /// Dependency mean latency in this phase.
    pub mean_ms: f64,
    /// Dependency servers in this phase.
    pub servers: usize,
}

/// What one limiter did in one phase.
#[derive(Debug, Clone, PartialEq)]
pub struct PhaseResult {
    /// Phase name.
    pub phase: &'static str,
    /// Calls offered.
    pub offered: u64,
    /// Calls answered in time.
    pub ok: u64,
    /// Calls rejected by the limit.
    pub rejected: u64,
    /// Calls that timed out.
    pub timeouts: u64,
    /// Successful-call latency, microseconds.
    pub p50_us: u64,
    /// 99th percentile.
    pub p99_us: u64,
    /// Mean limit seen by arrivals.
    pub mean_limit: f64,
}

/// One limiter in front of one dependency (FIFO servers, as many as the
/// phase says), over a sequence of phases; calls time out after
/// `timeout_ms`. Returns the result per phase and the limit every 100 ms.
pub fn simulate_limiter(
    limit: Box<dyn Limit>,
    phases: &[Phase],
    timeout_ms: u64,
    seed: u64,
) -> (Vec<PhaseResult>, Vec<usize>) {
    // Arrivals and service factors from their own seed: every limiter sees
    // the same calls.
    let mut rng = SplitMix64::new(seed);
    let mut calls: Vec<(u64, f64, usize)> = Vec::new();
    let mut from = 0f64;
    for (pi, ph) in phases.iter().enumerate() {
        let mut t = from;
        let end = from + ph.ms as f64 * 1000.0;
        loop {
            t += rng.exp(1e6 / ph.rate_per_s);
            if t >= end {
                break;
            }
            calls.push((t as u64, rng.exp(1.0), pi));
        }
        from = end;
    }
    let timeout = timeout_ms * 1000;
    let mut pool: Bulkhead<usize> = Bulkhead::new("dep", limit, 0);
    // Free time of each server; a phase uses the first `servers` of them
    // (calls already running on a removed server still finish).
    let mut free = vec![0u64; phases.iter().map(|p| p.servers).max().unwrap_or(1)];
    let mut heap: BinaryHeap<Reverse<(u64, usize, bool, u64)>> = BinaryHeap::new();
    let hists: Vec<Histogram> = phases.iter().map(|_| Histogram::fine_us()).collect();
    let mut res: Vec<PhaseResult> = phases
        .iter()
        .map(|p| PhaseResult {
            phase: p.name,
            offered: 0,
            ok: 0,
            rejected: 0,
            timeouts: 0,
            p50_us: 0,
            p99_us: 0,
            mean_limit: 0.0,
        })
        .collect();
    let mut limit_sum = vec![0f64; phases.len()];
    let mut timeline = Vec::new();
    let mut next_tick = 0u64;
    let release = |heap: &mut BinaryHeap<Reverse<(u64, usize, bool, u64)>>,
                   pool: &mut Bulkhead<usize>,
                   res: &mut Vec<PhaseResult>,
                   upto: u64| {
        while let Some(Reverse((at, c, dropped, started))) = heap.peek().copied() {
            if at > upto {
                break;
            }
            heap.pop();
            let ph = calls[c].2;
            if dropped {
                res[ph].timeouts += 1;
            } else {
                res[ph].ok += 1;
                hists[ph].observe(at - calls[c].0);
            }
            pool.release(Some(Sample {
                rtt_us: at - started,
                dropped,
            }));
        }
    };
    for (c, &(t, factor, ph)) in calls.iter().enumerate() {
        release(&mut heap, &mut pool, &mut res, t);
        while t >= next_tick {
            timeline.push(pool.limit());
            next_tick += 100_000;
        }
        res[ph].offered += 1;
        limit_sum[ph] += pool.limit() as f64;
        match pool.try_acquire(c) {
            Admit::Run(_) => {
                let service = (phases[ph].mean_ms * 1000.0 * factor).max(1.0) as u64;
                let n = phases[ph].servers;
                let i = (0..n).min_by_key(|i| (free[*i], *i)).unwrap();
                let finish = free[i].max(t) + service;
                free[i] = finish;
                let deadline = t + timeout;
                if finish > deadline {
                    heap.push(Reverse((deadline, c, true, t)));
                } else {
                    heap.push(Reverse((finish, c, false, t)));
                }
            }
            _ => res[ph].rejected += 1,
        }
    }
    release(&mut heap, &mut pool, &mut res, u64::MAX);
    for (i, r) in res.iter_mut().enumerate() {
        let (p50, _, p99) = hists[i].percentiles();
        r.p50_us = p50;
        r.p99_us = p99;
        r.mean_limit = crate::rng::round_to(limit_sum[i] / r.offered.max(1) as f64, 1);
    }
    (res, timeline)
}

/// The limiter comparison of the worked examples: a dependency with 20
/// servers and 10 ms calls (capacity 2,000 calls/s) offered 1,000 calls/s;
/// then three times that; then back to 1,000/s but the dependency loses
/// half its servers (capacity 1,000/s, as busy as it can be); then
/// recovered. Calls time out after 200 ms.
pub fn limiter_phases() -> Vec<Phase> {
    let p = |name, ms, rate_per_s, servers| Phase {
        name,
        ms,
        rate_per_s,
        mean_ms: 10.0,
        servers,
    };
    vec![
        p("normal", 2_000, 1_000.0, 20),
        p("overload x3", 3_000, 3_000.0, 20),
        p("half the servers", 3_000, 1_000.0, 10),
        p("recovered", 2_000, 1_000.0, 20),
    ]
}

/// The limiters compared in the worked example: a fixed pool sized for a
/// quiet day, one sized for the worst day, AIMD that backs off only on a
/// timeout (200 ms), AIMD that also backs off on a call slower than 30 ms,
/// and gradient.
pub fn limiters() -> Vec<(&'static str, Box<dyn Limit>)> {
    vec![
        ("fixed 12", Box::new(FixedLimit(12)) as Box<dyn Limit>),
        ("fixed 100", Box::new(FixedLimit(100))),
        (
            "aimd, timeouts only",
            Box::new(AimdLimit::new(20, 1, 200, 200_000)),
        ),
        (
            "aimd, slow above 30 ms",
            Box::new(AimdLimit::new(20, 1, 200, 30_000)),
        ),
        (
            "gradient",
            Box::new(GradientLimit::new(20, 1, 200, 200_000)),
        ),
    ]
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::limit::erlang_b;

    #[test]
    fn pool_simulation_matches_erlang_b_and_littles_law() {
        // 10 erlangs into 12 slots.
        let r = simulate_pool(500.0, 20.0, 12, 200_000, 9);
        let b = erlang_b(10.0, 12);
        assert!((r.blocking - b).abs() < 0.01, "{} vs {b}", r.blocking);
        assert!(
            (r.mean_in_flight - r.littles_law).abs() / r.littles_law < 0.03,
            "{} vs {}",
            r.mean_in_flight,
            r.littles_law
        );
    }

    #[test]
    fn fixed_limits_follow_the_workload() {
        let w = standard_workload();
        let l = fixed_limits(&w, PLANNED_PEAK, PLANNED_BLOCKING);
        assert_eq!(w.threads, l.iter().sum::<usize>());
        // B (30 ms) needs more slots than A (20 ms) at the same rate.
        assert!(l[1] > l[0] && l[0] > l[2], "{l:?}");
    }

    #[test]
    fn request_sequence_is_reproducible_and_has_the_flood() {
        let w = standard_workload();
        let a = requests(&w);
        let b = requests(&w);
        assert_eq!(a.len(), b.len());
        assert!(a
            .iter()
            .zip(&b)
            .all(|(x, y)| x.t_us == y.t_us && x.tenant == y.tenant));
        let noisy = a.iter().filter(|s| s.tenant == 0).count() as f64;
        assert!((noisy - 50_000.0).abs() < 1_000.0, "{noisy}");
        assert!(a.windows(2).all(|p| p[0].t_us <= p[1].t_us));
    }

    #[test]
    fn small_run_conserves_requests() {
        let mut w = standard_workload();
        w.duration_ms = 3_000;
        w.noisy_from_ms = 1_000;
        w.noisy_to_ms = 2_000;
        w.slow_from_ms = 1_000;
        w.slow_to_ms = 2_000;
        for cfg in standard_configs(&w) {
            let r = simulate(&w, &cfg);
            let ok_total = r.requests - r.rejected - r.timeouts;
            assert!(ok_total >= r.healthy_ok, "{}", cfg.name);
            assert_eq!(r.timeline.len(), 3);
            assert!(r.healthy_requests > 0);
        }
    }

    #[test]
    fn limiter_simulation_counts_every_call() {
        let (res, timeline) =
            simulate_limiter(Box::new(FixedLimit(40)), &limiter_phases()[..2], 200, 1);
        for r in &res {
            assert_eq!(r.offered, r.ok + r.rejected + r.timeouts);
        }
        assert_eq!(timeline.len(), 50);
        assert!(timeline.iter().all(|l| *l == 40));
    }
}
