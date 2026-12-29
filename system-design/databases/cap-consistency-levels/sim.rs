//! The `make load-test` simulation: 5 replicas in 2 regions, 20 clients, a
//! 10 s partition between the regions, one run per consistency level.
//!
//! Every run drives the real [`Cluster`] on the virtual clock with the same
//! workload (same seed): 10 clients per region, each in a closed loop
//! (think time exp(20 ms)) choosing a key from a Zipf distribution and an
//! operation: 50% reads, 35% blind writes of a unique value, 15%
//! increments of a counter key done as read-modify-write (read `n`, write
//! `n + 1`, no compare-and-set). The regions are cut apart from 10 s to 20 s;
//! the clients stop at 30 s and the run continues until the replicas have
//! converged (or 10 s more). After a failed request a client waits (an
//! exponential backoff with full jitter) and then goes on with its next
//! random operation; the failed one is not repeated.
//!
//! Each run reports availability (overall and per region during the
//! partition), latency outside the partition per region (where the
//! cross-region round trip shows), the [`crate::checker`] verdicts
//! (linearizability violations, stale reads, read-your-writes, monotonic
//! reads, causal), lost increments under last-writer-wins, and convergence
//! after healing: keys divergent at the heal, keys repaired by hints, read
//! repair and anti-entropy, and the time until every replica holds every
//! version that existed anywhere when the partition healed.
//!
//! Author: Animesh Kumar Dubey

use crate::checker::{check_linearizable, check_sessions, HOp, LinReport, SessionReport};
use crate::cluster::{Cl, Cluster, ClusterConfig, OpResult, Outcome, ReadRepair, Request, Step};
use crate::metrics::Histogram;
use crate::rng::{SplitMix64, Zipf};
use crate::session::Session;
use crate::version::{NodeId, Ts};
use std::collections::{BTreeMap, HashMap};

/// The modelled workload.
#[derive(Debug, Clone)]
pub struct Workload {
    /// Clients in each region.
    pub clients_per_region: Vec<usize>,
    /// When clients stop sending, ms.
    pub duration_ms: u64,
    /// The partition between the regions: (start, end) in ms.
    pub partition_ms: (u64, u64),
    /// Register keys (written with unique values, checked for linearizability).
    pub register_keys: usize,
    /// Counter keys (read-modify-write increments).
    pub counter_keys: usize,
    /// Zipf exponent for picking keys.
    pub zipf_s: f64,
    /// Share of reads.
    pub read_share: f64,
    /// Share of blind writes (the rest are increments).
    pub write_share: f64,
    /// Mean think time between operations, ms.
    pub think_ms: f64,
    /// Share of requests a client sends to a coordinator in the other
    /// region (a roaming user, a geo-DNS failover); the rest go to a random
    /// coordinator in its own region.
    pub roam_share: f64,
    /// Back off exponentially (full jitter) after a failure.
    pub backoff: bool,
    /// Backoff base and cap, ms.
    pub backoff_ms: (f64, f64),
    /// Linearizability search budget per segment.
    pub check_budget: u64,
    /// Seed of the workload's random numbers.
    pub seed: u64,
}

impl Default for Workload {
    fn default() -> Self {
        Workload {
            clients_per_region: vec![10, 10],
            duration_ms: 30_000,
            partition_ms: (10_000, 20_000),
            register_keys: 200,
            counter_keys: 8,
            zipf_s: 1.0,
            read_share: 0.50,
            write_share: 0.35,
            think_ms: 20.0,
            roam_share: 0.10,
            backoff: true,
            backoff_ms: (50.0, 2_000.0),
            check_budget: 200_000,
            seed: 7,
        }
    }
}

/// One configuration to run.
#[derive(Debug, Clone)]
pub struct SimConfig {
    /// Name in the tables.
    pub name: &'static str,
    /// The level for reads and writes.
    pub cl: Cl,
    /// Clients use session tokens (read-your-writes, monotonic, causal).
    pub tokens: bool,
    /// Read repair mode.
    pub read_repair: ReadRepair,
}

/// The configurations of `make load-test`.
pub fn standard_configs() -> Vec<SimConfig> {
    let c = |name, cl, tokens| SimConfig {
        name,
        cl,
        tokens,
        read_repair: ReadRepair::Blocking,
    };
    vec![
        c("ONE", Cl::One, false),
        c("ONE + session tokens", Cl::One, true),
        c("LOCAL_QUORUM", Cl::LocalQuorum, false),
        c("QUORUM", Cl::Quorum, false),
        c("ALL", Cl::All, false),
    ]
}

/// What one run measured.
#[derive(Debug, Clone, Default)]
pub struct SimReport {
    /// Configuration name.
    pub name: String,
    /// The level.
    pub cl: &'static str,
    /// Requests sent.
    pub requests: u64,
    /// Requests that met the level.
    pub ok: u64,
    /// Refused (fail fast).
    pub unavailable: u64,
    /// Timed out.
    pub timeouts: u64,
    /// Requests and successes during the partition, per region.
    pub partition_by_region: Vec<(u64, u64)>,
    /// Latency of successful requests, all of them, microseconds (p50, p95, p99).
    pub latency_us: (u64, u64, u64),
    /// Outside the partition, per region, requests to a coordinator in the
    /// client's own region only (p50, p95, p99): the PACELC "else" view.
    pub normal_latency_by_region: Vec<(u64, u64, u64)>,
    /// Linearizability of the register keys.
    pub lin: LinReport,
    /// Session and causality checks over every register operation.
    pub sessions: SessionReport,
    /// Increments acknowledged.
    pub increments_acked: u64,
    /// Sum of the counters after convergence.
    pub counter_total: u64,
    /// Acknowledged increments missing from the counters.
    pub lost_updates: u64,
    /// Keys whose replicas differed at the moment the partition healed.
    pub divergent_at_heal: usize,
    /// Repairs (replica states changed) after the heal, by mechanism.
    pub repaired_after_heal: BTreeMap<&'static str, u64>,
    /// Hints stored over the whole run.
    pub hints_stored: u64,
    /// Hints not stored (replica down longer than the hint window).
    pub hints_skipped: u64,
    /// Time from the heal until every replica held every version that
    /// existed anywhere at the heal (None: not within 10 s of the end).
    pub converge_ms: Option<u64>,
    /// Keys still divergent at the end.
    pub divergent_at_end: usize,
}

impl SimReport {
    /// Successful share of all requests, percent.
    pub fn availability_pct(&self) -> f64 {
        100.0 * self.ok as f64 / self.requests.max(1) as f64
    }

    /// Successful share during the partition in one region, percent.
    pub fn partition_availability_pct(&self, region: usize) -> f64 {
        let (n, ok) = self.partition_by_region[region];
        100.0 * ok as f64 / n.max(1) as f64
    }
}

#[derive(Debug, Clone)]
enum Phase {
    Idle,
    Busy,
    IncGet(String),
    IncPut,
}

struct ClientState {
    region: usize,
    session: Session,
    phase: Phase,
    failures: u32,
}

const PARTITION: u64 = u64::MAX - 1;
const HEAL: u64 = u64::MAX - 2;
const SAMPLE: u64 = u64::MAX - 3;

/// The lesson's cluster for the simulation.
pub fn sim_cluster(cfg: &SimConfig, seed: u64) -> ClusterConfig {
    ClusterConfig {
        read_repair: cfg.read_repair,
        seed,
        ..ClusterConfig::two_regions()
    }
}

/// Run one configuration.
pub fn run(w: &Workload, cfg: &SimConfig) -> SimReport {
    let mut c = Cluster::new(sim_cluster(cfg, w.seed ^ 0xC1u64));
    let mut rng = SplitMix64::new(w.seed);
    let reg_zipf = Zipf::new(w.register_keys, w.zipf_s);
    let ctr_zipf = Zipf::new(w.counter_keys, w.zipf_s);
    let mut clients: Vec<ClientState> = Vec::new();
    let regions = w.clients_per_region.len();
    let region_nodes: Vec<Vec<NodeId>> = (0..regions).map(|r| c.region_nodes(r)).collect();
    for (r, &n) in w.clients_per_region.iter().enumerate() {
        for _ in 0..n {
            let id = clients.len() as u64 + 1;
            clients.push(ClientState {
                region: r,
                session: Session::new(id, r, true),
                phase: Phase::Idle,
                failures: 0,
            });
        }
    }
    for i in 0..clients.len() {
        let t = (rng.exp(w.think_ms) * 1000.0) as u64;
        c.wake_at(t, i as u64);
    }
    let (p0, p1) = (w.partition_ms.0 * 1000, w.partition_ms.1 * 1000);
    c.wake_at(p0, PARTITION);
    c.wake_at(p1, HEAL);
    let end = w.duration_ms * 1000;
    let horizon = end + 10_000_000;

    let mut owner: HashMap<u64, usize> = HashMap::new();
    let mut results: Vec<OpResult> = Vec::new();
    let mut increments_acked: BTreeMap<String, u64> = BTreeMap::new();
    let mut targets: Option<Vec<(String, Ts)>> = None;
    let mut repaired_at_heal = BTreeMap::new();
    let mut rep = SimReport {
        name: cfg.name.to_string(),
        cl: cfg.cl.as_str(),
        partition_by_region: vec![(0, 0); w.clients_per_region.len()],
        ..SimReport::default()
    };

    let issue = |c: &mut Cluster,
                 cl: &mut ClientState,
                 req: Request,
                 owner: &mut HashMap<u64, usize>,
                 i: usize,
                 rng: &mut SplitMix64| {
        let r = if regions > 1 && rng.chance(w.roam_share) {
            (cl.region + 1) % regions
        } else {
            cl.region
        };
        let nodes = &region_nodes[r];
        let coord = nodes[rng.below(nodes.len() as u64) as usize];
        let id = c.submit(req.via(coord));
        owner.insert(id, i);
    };

    while let Some(step) = c.next_step(horizon) {
        match step {
            Step::Wake(PARTITION) => c.partition_regions(),
            Step::Wake(HEAL) => {
                c.heal();
                rep.divergent_at_heal = c.divergent_keys().len();
                targets = Some(
                    c.keys()
                        .into_iter()
                        .map(|k| (k.clone(), c.max_replica_ts(&k)))
                        .collect(),
                );
                repaired_at_heal = c.stats.repaired.clone();
                c.wake_at(c.now() + 50_000, SAMPLE);
            }
            Step::Wake(SAMPLE) => {
                let t = targets.as_ref().expect("set at heal");
                if t.iter().all(|(k, ts)| c.min_replica_ts(k) >= *ts) {
                    rep.converge_ms = Some((c.now() - p1) / 1000);
                    if c.now() >= end {
                        break;
                    }
                } else {
                    c.wake_at(c.now() + 50_000, SAMPLE);
                }
            }
            Step::Wake(i) => {
                let i = i as usize;
                if c.now() >= end {
                    continue;
                }
                let cl = &mut clients[i];
                cl.phase = Phase::Busy;
                let u = rng.next_f64();
                let tokens = cfg.tokens;
                let req = if u < w.read_share {
                    let key = format!("r{}", reg_zipf.sample(&mut rng) - 1);
                    if tokens {
                        cl.session.get(&key, cfg.cl)
                    } else {
                        Request::get(i as u64 + 1, cl.region, &key, cfg.cl)
                    }
                } else if u < w.read_share + w.write_share {
                    let key = format!("r{}", reg_zipf.sample(&mut rng) - 1);
                    let value = format!("v{}", c.now());
                    if tokens {
                        cl.session.put(&key, &value, cfg.cl)
                    } else {
                        Request::put(i as u64 + 1, cl.region, &key, &value, cfg.cl)
                    }
                } else {
                    let key = format!("c{}", ctr_zipf.sample(&mut rng) - 1);
                    cl.phase = Phase::IncGet(key.clone());
                    if tokens {
                        cl.session.get(&key, cfg.cl)
                    } else {
                        Request::get(i as u64 + 1, cl.region, &key, cfg.cl)
                    }
                };
                issue(&mut c, &mut clients[i], req, &mut owner, i, &mut rng);
            }
            Step::Done(r) => {
                let Some(i) = owner.remove(&r.id) else {
                    continue;
                };
                let in_partition = r.start_us >= p0 && r.start_us < p1;
                if in_partition {
                    let e = &mut rep.partition_by_region[r.region];
                    e.0 += 1;
                    e.1 += u64::from(r.ok());
                }
                let cl = &mut clients[i];
                if cfg.tokens {
                    cl.session.observe(&r);
                }
                let mut next_now = false;
                match std::mem::replace(&mut cl.phase, Phase::Idle) {
                    Phase::IncGet(key) if r.ok() && c.now() < end => {
                        let n: u64 = r.value().and_then(|v| v.parse().ok()).unwrap_or(0);
                        let value = (n + 1).to_string();
                        let req = if cfg.tokens {
                            cl.session.put(&key, &value, cfg.cl)
                        } else {
                            Request::put(i as u64 + 1, cl.region, &key, &value, cfg.cl)
                        };
                        cl.phase = Phase::IncPut;
                        issue(&mut c, &mut clients[i], req, &mut owner, i, &mut rng);
                        next_now = true;
                    }
                    Phase::IncPut if r.ok() => {
                        *increments_acked.entry(r.key.clone()).or_insert(0) += 1;
                    }
                    _ => {}
                }
                let cl = &mut clients[i];
                if !next_now {
                    let wait_ms = if r.ok() || !w.backoff {
                        cl.failures = if r.ok() { 0 } else { cl.failures };
                        rng.exp(w.think_ms)
                    } else {
                        cl.failures += 1;
                        let cap = (w.backoff_ms.0 * f64::from(1u32 << cl.failures.min(10)))
                            .min(w.backoff_ms.1);
                        rng.next_f64() * cap
                    };
                    let t = c.now() + (wait_ms * 1000.0) as u64;
                    c.wake_at(t, i as u64);
                }
                results.push(r);
            }
        }
    }

    // Latency and availability.
    let all = Histogram::fine_us();
    let by_region: Vec<Histogram> = (0..regions).map(|_| Histogram::fine_us()).collect();
    let calm_after = p1 + 2_000_000;
    for r in &results {
        rep.requests += 1;
        match r.outcome {
            Outcome::Ok => {
                rep.ok += 1;
                all.observe(r.latency_us());
                let local = c.region_of(r.coordinator) == r.region;
                if local && (r.start_us < p0 || r.start_us >= calm_after) {
                    by_region[r.region].observe(r.latency_us());
                }
            }
            Outcome::Unavailable | Outcome::Conflict => rep.unavailable += 1,
            Outcome::Timeout => rep.timeouts += 1,
        }
    }
    rep.latency_us = all.percentiles();
    rep.normal_latency_by_region = by_region.iter().map(|h| h.percentiles()).collect();

    // The checker.
    let history: Vec<HOp> = results.iter().filter_map(HOp::from_result).collect();
    let registers: Vec<HOp> = history
        .iter()
        .filter(|h| h.key.starts_with('r'))
        .cloned()
        .collect();
    rep.lin = check_linearizable(&registers, w.check_budget);
    rep.sessions = check_sessions(&history);

    // Counters after convergence: the newest version any replica holds.
    rep.increments_acked = increments_acked.values().sum();
    for k in 0..w.counter_keys {
        let key = format!("c{k}");
        let acked = increments_acked.get(&key).copied().unwrap_or(0);
        let mut best: Option<(Ts, u64)> = None;
        for n in c.ring().replicas(&key) {
            for v in c.replica_versions(n, &key) {
                let val = v.val.render().parse().unwrap_or(0);
                if best.is_none_or(|(t, _)| v.ts > t) {
                    best = Some((v.ts, val));
                }
            }
        }
        let fin = best.map_or(0, |b| b.1);
        rep.counter_total += fin;
        rep.lost_updates += acked.saturating_sub(fin);
    }

    for (k, v) in &c.stats.repaired {
        let d = v - repaired_at_heal.get(k).copied().unwrap_or(0);
        if d > 0 {
            rep.repaired_after_heal.insert(*k, d);
        }
    }
    rep.hints_stored = c.stats.hints_stored;
    rep.hints_skipped = c.stats.hints_skipped_window;
    rep.divergent_at_end = c.divergent_keys().len();
    rep
}

/// QUORUM with and without backoff: how many requests the clients on the
/// minority side send during the partition (the retry storm), and how many
/// of them were refused. Returns ((with backoff), (without)).
pub fn retry_storm() -> ((u64, u64), (u64, u64)) {
    let cfg = &standard_configs()[3];
    let mut w = Workload::default();
    let with = run(&w, cfg);
    w.backoff = false;
    let without = run(&w, cfg);
    let side = |r: &SimReport| {
        let (n, ok) = r.partition_by_region[1];
        (n, n - ok)
    };
    (side(&with), side(&without))
}

/// Run every standard configuration on the default workload.
pub fn run_standard() -> (Workload, Vec<SimReport>) {
    let w = Workload::default();
    let reports = standard_configs().iter().map(|cfg| run(&w, cfg)).collect();
    (w, reports)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn short() -> Workload {
        Workload {
            clients_per_region: vec![3, 3],
            duration_ms: 6_000,
            partition_ms: (2_000, 4_000),
            register_keys: 10,
            counter_keys: 2,
            ..Workload::default()
        }
    }

    #[test]
    fn quorum_is_linearizable_and_refuses_the_minority_side() {
        let cfg = &standard_configs()[3];
        assert_eq!(cfg.name, "QUORUM");
        let r = run(&short(), cfg);
        assert!(r.requests > 500, "{}", r.requests);
        assert!(r.lin.linearizable(), "{:?}", r.lin);
        assert_eq!(
            (r.sessions.stale_reads, r.sessions.read_your_writes),
            (0, 0)
        );
        // Roaming clients (10% of requests go to the other region's
        // coordinator) are refused on both sides, so neither side is at
        // exactly 100% or 0%.
        let (a, b) = (
            r.partition_availability_pct(0),
            r.partition_availability_pct(1),
        );
        assert!(a > 80.0 && b < 25.0, "us-east {a:.1}%, eu-west {b:.1}%");
        assert!(r.converge_ms.is_some(), "{r:?}");
    }

    #[test]
    fn one_is_available_everywhere_but_not_linearizable() {
        let r = run(&short(), &standard_configs()[0]);
        assert!(r.partition_availability_pct(1) > 99.0);
        assert!(r.lin.violations > 0);
        assert!(r.sessions.stale_reads > 0);
    }

    #[test]
    fn the_same_seed_gives_the_same_report() {
        let a = run(&short(), &standard_configs()[2]);
        let b = run(&short(), &standard_configs()[2]);
        assert_eq!(format!("{a:?}"), format!("{b:?}"));
    }
}
