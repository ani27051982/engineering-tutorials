//! Load tests: a deterministic fleet simulation on a virtual clock, and a
//! short real HTTP run.
//!
//! **The simulation** ([`simulate`]) drives the real code: a [`Fleet`] of
//! [`crate::node::IdNode`]s, each on its own `FakeClock`, with worker
//! numbers leased from per-datacenter [`crate::lease::LeaseStore`]s and a
//! router in front. Virtual time moves one millisecond at a time:
//!
//! 1. lease keepers run (renewals every TTL/3);
//! 2. scheduled clock jumps are applied (a node's clock steps back);
//! 3. requests arrive (a steady base rate plus regular bursts, some from
//!    one hot client), each is routed, queued behind the node's earlier
//!    work, and served by calling `next_id()` for real. When a node uses up
//!    its 2^sequence_bits IDs in a millisecond, the generator sleeps on its
//!    clock, and that sleep becomes queueing delay for everything behind it.
//!    A refused request is retried once on another node.
//!
//! Everything is integer arithmetic on a seeded `SplitMix64`, so the
//! numbers are the same on every machine and are checked against
//! `tests/regression/golden/loadtest.json`.
//!
//! **The HTTP run** ([`http_run`]) starts the real `IdService` on
//! 127.0.0.1:0 and has a few client threads ask for IDs over TCP. Its
//! timings depend on the machine, so only its correctness is checked: no
//! errors, every ID distinct, and `/metrics` counting exactly the IDs the
//! clients received.
//!
//! Author: Animesh Kumar Dubey

use crate::clock::SystemClock;
use crate::fleet::{ksort, Fleet, FleetConfig, KSort, Policy};
use crate::http::{send, Server};
use crate::metrics::Histogram;
use crate::node::{Layout, Rollback};
use crate::rng::{Rng, SplitMix64};
use crate::server::{IdService, ServiceConfig};
use crate::snowflake::TUTORIAL_EPOCH_MS;
use std::collections::HashSet;
use std::io;
use std::sync::{Arc, Mutex};
use std::time::Instant;

/// The demand.
#[derive(Debug, Clone, Copy)]
pub struct Workload {
    /// Simulated milliseconds.
    pub duration_ms: u64,
    /// IDs asked for per ms outside bursts.
    pub base_ids_per_ms: u64,
    /// IDs asked for per ms during a burst.
    pub burst_ids_per_ms: u64,
    /// A burst starts every this many ms ...
    pub burst_every_ms: u64,
    /// ... and lasts this long.
    pub burst_len_ms: u64,
    /// IDs per request (`count`).
    pub ids_per_request: u64,
    /// Percent of requests from one hot client (key 0, in datacenter 0; the
    /// other clients are spread evenly over the datacenters).
    pub hot_client_pct: u64,
    /// Seed for arrivals and clients.
    pub seed: u64,
}

/// A clock step injected into one node.
#[derive(Debug, Clone, Copy)]
pub struct ClockJump {
    /// Simulated ms when it happens.
    pub at_ms: u64,
    /// Node (flat index); `usize::MAX` means the last node.
    pub node: usize,
    /// Change in ms (negative: the clock steps back).
    pub delta_ms: i64,
}

/// One simulated configuration.
#[derive(Debug, Clone)]
pub struct SimConfig {
    /// Name for the table.
    pub name: String,
    /// Nodes in each datacenter.
    pub nodes_per_dc: Vec<usize>,
    /// Layout, strategy, routing, costs.
    pub fleet: FleetConfig,
    /// The demand.
    pub workload: Workload,
    /// Clock steps to inject.
    pub jumps: Vec<ClockJump>,
    /// Static clock skew between nodes: node i is off by a value in
    /// `-spread..=spread` ms.
    pub skew_spread_ms: i64,
}

/// What one configuration did.
#[derive(Debug, Clone, PartialEq)]
pub struct SimReport {
    /// Configuration name.
    pub name: String,
    /// Nodes.
    pub nodes: u64,
    /// Datacenters.
    pub datacenters: u64,
    /// Fleet ceiling: nodes x 2^sequence_bits x 1,000.
    pub capacity_ids_per_s: u64,
    /// Requests that arrived.
    pub requests: u64,
    /// Requests answered with IDs.
    pub ok: u64,
    /// Requests refused after the retry.
    pub failed: u64,
    /// Second attempts.
    pub retries: u64,
    /// IDs delivered in answered requests.
    pub ids: u64,
    /// IDs made, including those in refused requests (gaps, not duplicates).
    pub ids_made: u64,
    /// Delivered IDs per simulated second.
    pub ids_per_s: u64,
    /// Most IDs made in any 10 ms window, per second.
    pub peak_ids_per_s: u64,
    /// Times a node's sequence ran out in a millisecond.
    pub exhaustion_waits: u64,
    /// Milliseconds nodes slept for that.
    pub exhaustion_wait_ms: u64,
    /// Clock steps seen by nodes.
    pub rollback_events: u64,
    /// Milliseconds nodes slept through steps.
    pub rollback_wait_ms: u64,
    /// Lease renewals.
    pub lease_renewals: u64,
    /// Latency of answered requests, us.
    pub p50_us: u64,
    /// p95, us.
    pub p95_us: u64,
    /// p99, us.
    pub p99_us: u64,
    /// Slowest, us.
    pub max_us: u64,
    /// Requests served by the busiest node, percent of all answered.
    pub busiest_node_pct: u64,
    /// IDs made more than once (must be 0).
    pub duplicates: u64,
    /// Order across the fleet.
    pub ksort: KSort,
}

impl SimReport {
    /// `failed / requests`.
    pub fn error_rate(&self) -> f64 {
        if self.requests == 0 {
            0.0
        } else {
            self.failed as f64 / self.requests as f64
        }
    }
}

/// The workload every standard configuration gets: 2 s of 100 IDs/ms with a
/// 20 ms burst of 800 IDs/ms every 200 ms, 10 IDs per request, 40% of the
/// requests from one hot client in datacenter 0.
pub fn standard_workload() -> Workload {
    Workload {
        duration_ms: 2_000,
        base_ids_per_ms: 100,
        burst_ids_per_ms: 800,
        burst_every_ms: 200,
        burst_len_ms: 20,
        ids_per_request: 10,
        hot_client_pct: 40,
        seed: 2026,
    }
}

/// The four configurations of `make load-test`: 1, 4 and 16 nodes with
/// least-loaded routing, and 16 nodes with sticky routing. Every node uses
/// the 41/5/9/8 layout (256 IDs per ms) and waits out clock steps of up to
/// 10 ms. Two steps are injected: node 0 steps back 5 ms at 700 ms and the
/// last node steps back 30 ms at 1,300 ms.
pub fn standard_configs() -> Vec<SimConfig> {
    let fleet = FleetConfig {
        layout: Layout::WIDE_FLEET,
        epoch_ms: TUTORIAL_EPOCH_MS,
        strategy: Rollback::Wait { max_ms: 10 },
        ttl_ms: 1_000,
        policy: Policy::LeastLoaded,
        request_cost_us: 20,
        id_cost_us: 1,
    };
    let jumps = vec![
        ClockJump {
            at_ms: 700,
            node: 0,
            delta_ms: -5,
        },
        ClockJump {
            at_ms: 1_300,
            node: usize::MAX,
            delta_ms: -30,
        },
    ];
    let mk = |name: &str, nodes: Vec<usize>, policy| SimConfig {
        name: name.to_string(),
        nodes_per_dc: nodes,
        fleet: FleetConfig { policy, ..fleet },
        workload: standard_workload(),
        jumps: jumps.clone(),
        skew_spread_ms: 2,
    };
    vec![
        mk("1 node", vec![1], Policy::LeastLoaded),
        mk("4 nodes (2 DCs)", vec![2, 2], Policy::LeastLoaded),
        mk("16 nodes (2 DCs)", vec![8, 8], Policy::LeastLoaded),
        mk("16 nodes, sticky routing", vec![8, 8], Policy::Sticky),
    ]
}

/// Run one configuration.
pub fn simulate(cfg: &SimConfig) -> SimReport {
    let w = cfg.workload;
    let start_ms = TUTORIAL_EPOCH_MS + 86_400_000;
    let mut fleet =
        Fleet::new(cfg.fleet, &cfg.nodes_per_dc, start_ms).expect("enough worker numbers");
    let n = fleet.len();
    let spread = cfg.skew_spread_ms;
    for i in 0..n {
        fleet.node_mut(i).skew_ms = (i as i64 * 7) % (2 * spread + 1) - spread;
    }
    let ndc = cfg.nodes_per_dc.len() as u64;
    let mut rng = SplitMix64::new(w.seed);
    let hist = Histogram::fine_us();
    let mut made: Vec<(u64, u64)> = Vec::new();
    let (mut requests, mut ok, mut failed, mut retries, mut ids) = (0u64, 0u64, 0u64, 0u64, 0u64);
    for ms in 0..w.duration_ms {
        let now_ms = start_ms + ms;
        fleet.tick_leases(now_ms);
        for j in cfg.jumps.iter().filter(|j| j.at_ms == ms) {
            let k = if j.node == usize::MAX { n - 1 } else { j.node };
            fleet.node_mut(k).skew_ms += j.delta_ms;
        }
        let rate = if ms % w.burst_every_ms < w.burst_len_ms {
            w.burst_ids_per_ms
        } else {
            w.base_ids_per_ms
        };
        let mut offsets: Vec<u64> = (0..rate / w.ids_per_request)
            .map(|_| rng.next_u64() % 1_000)
            .collect();
        offsets.sort_unstable();
        for off in offsets {
            let arrival = now_ms * 1_000 + off;
            let mut client_dc = (rng.next_u64() % ndc) as usize;
            let key = if rng.next_u64() % 100 < w.hot_client_pct {
                client_dc = 0; // one client lives in one datacenter
                0
            } else {
                1 + rng.next_u64() % 1_000
            };
            requests += 1;
            let mut tried = Vec::new();
            let mut answered = false;
            for attempt in 0..2 {
                let Some(k) = fleet.route(client_dc, key, arrival, &tried) else {
                    break;
                };
                if attempt > 0 {
                    retries += 1;
                }
                let cfg_fleet = *fleet.config();
                let s = fleet
                    .node_mut(k)
                    .serve(arrival, w.ids_per_request, &cfg_fleet);
                made.extend(s.ids.iter().copied());
                if s.error.is_none() {
                    hist.observe(s.finish_us - arrival);
                    ids += s.ids.len() as u64;
                    ok += 1;
                    answered = true;
                    break;
                }
                tried.push(k);
            }
            if !answered {
                failed += 1;
            }
        }
    }

    let unique: HashSet<u64> = made.iter().map(|&(_, id)| id).collect();
    let duplicates = made.len() as u64 - unique.len() as u64;
    made.sort_by_key(|&(t, _)| t); // stable: same-time IDs keep their order
    let mut windows = std::collections::HashMap::new();
    for &(t, _) in &made {
        *windows.entry(t / 10_000).or_insert(0u64) += 1;
    }
    let order: Vec<u64> = made.iter().map(|&(_, id)| id).collect();
    let stat = |f: fn(&crate::node::NodeStats) -> u64| {
        fleet.nodes().map(|n| f(n.node.stats())).sum::<u64>()
    };
    let (p50_us, p95_us, p99_us) = hist.percentiles();
    let layout = cfg.fleet.layout;
    SimReport {
        name: cfg.name.clone(),
        nodes: n as u64,
        datacenters: ndc,
        capacity_ids_per_s: n as u64 * layout.ids_per_ms() * 1_000,
        requests,
        ok,
        failed,
        retries,
        ids,
        ids_made: made.len() as u64,
        ids_per_s: ids * 1_000 / w.duration_ms,
        peak_ids_per_s: windows.values().copied().max().unwrap_or(0) * 100,
        exhaustion_waits: stat(|s| s.exhaustion_waits),
        exhaustion_wait_ms: stat(|s| s.exhaustion_wait_ms),
        rollback_events: stat(|s| s.rollback_events),
        rollback_wait_ms: stat(|s| s.rollback_wait_ms),
        lease_renewals: fleet.dcs.iter().map(|d| d.store.stats().renewed).sum(),
        p50_us,
        p95_us,
        p99_us,
        max_us: hist.max(),
        busiest_node_pct: fleet.nodes().map(|n| n.served).max().unwrap_or(0) * 100 / ok.max(1),
        duplicates,
        ksort: ksort(&order, &layout),
    }
}

/// The result of [`http_run`].
#[derive(Debug, Clone, PartialEq)]
pub struct HttpReport {
    /// Client threads.
    pub clients: u64,
    /// Requests sent.
    pub requests: u64,
    /// Requests that did not get a 200.
    pub errors: u64,
    /// IDs received.
    pub ids: u64,
    /// Distinct IDs received.
    pub unique_ids: u64,
    /// IDs the service's `/metrics` says it issued.
    pub metrics_ids: u64,
    /// Requests the latency histogram on `/metrics` counted.
    pub metrics_requests: u64,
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
    /// The correctness checks: no errors, every ID distinct, the counts add
    /// up, and `/metrics` agrees with the clients.
    pub fn is_correct(&self, count: u64) -> bool {
        self.errors == 0
            && self.ids == self.requests * count
            && self.unique_ids == self.ids
            && self.metrics_ids == self.ids
            && self.metrics_requests >= self.requests
    }
}

/// The value of an un-labelled or labelled sample line in Prometheus text.
pub fn metric_value(text: &str, series: &str) -> Option<u64> {
    text.lines()
        .find_map(|l| l.strip_prefix(series)?.strip_prefix(' '))
        .and_then(|v| v.trim().parse().ok())
}

/// Start the ID service on 127.0.0.1:0 and have `clients` threads each send
/// `per_client` requests for `count` Snowflake IDs.
pub fn http_run(clients: u64, per_client: u64, count: u64) -> io::Result<HttpReport> {
    let mut seed = 0;
    let service = Arc::new(
        IdService::new(ServiceConfig {
            clock: Arc::new(SystemClock),
            rng: Box::new(move || {
                seed += 1;
                Box::new(SplitMix64::new(seed)) as Box<dyn Rng>
            }),
            epoch_ms: TUTORIAL_EPOCH_MS,
            datacenter: 1,
            worker: 1,
            segment_size: 1_000,
        })
        .map_err(|e| io::Error::other(e.to_string()))?,
    );
    let server = Server::start("127.0.0.1:0", service.clone().handler())?;
    let addr = server.local_addr();
    let hist = Arc::new(Histogram::latency_us());
    let seen = Arc::new(Mutex::new((0u64, HashSet::new(), 0u64))); // (ids, unique, errors)
    let target = format!("/snowflake?count={count}");
    let started = Instant::now();
    let handles: Vec<_> = (0..clients)
        .map(|_| {
            let (hist, seen, target) = (hist.clone(), seen.clone(), target.clone());
            std::thread::spawn(move || {
                for _ in 0..per_client {
                    let t = Instant::now();
                    let r = send(addr, "GET", &target, &[], "");
                    hist.observe(t.elapsed().as_micros() as u64);
                    let mut s = seen.lock().unwrap_or_else(|p| p.into_inner());
                    match r {
                        Ok((200, _, body)) => {
                            for id in body
                                .split('"')
                                .filter(|p| !p.is_empty() && p.bytes().all(|b| b.is_ascii_digit()))
                            {
                                s.0 += 1;
                                s.1.insert(id.to_string());
                            }
                        }
                        _ => s.2 += 1,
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
    let s = seen.lock().unwrap_or_else(|p| p.into_inner());
    let requests = clients * per_client;
    let (p50_us, p95_us, p99_us) = hist.percentiles();
    Ok(HttpReport {
        clients,
        requests,
        errors: s.2,
        ids: s.0,
        unique_ids: s.1.len() as u64,
        metrics_ids: metric_value(&metrics, "idgen_ids_issued_total{scheme=\"snowflake\"}")
            .unwrap_or(0),
        metrics_requests: metric_value(&metrics, "idgen_request_duration_seconds_count")
            .unwrap_or(0),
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

    fn small(name: &str, nodes: Vec<usize>, policy: Policy) -> SimConfig {
        let mut c = standard_configs().remove(0);
        c.name = name.into();
        c.nodes_per_dc = nodes;
        c.fleet.policy = policy;
        c.workload.duration_ms = 400;
        c.jumps.iter_mut().for_each(|j| j.at_ms /= 4);
        c
    }

    #[test]
    fn more_nodes_fewer_waits_and_never_a_duplicate() {
        let one = simulate(&small("1", vec![1], Policy::LeastLoaded));
        let four = simulate(&small("4", vec![2, 2], Policy::LeastLoaded));
        for r in [&one, &four] {
            assert_eq!(r.duplicates, 0, "{}", r.name);
            assert_eq!(r.ok + r.failed, r.requests);
            assert_eq!(r.ids, r.ok * 10);
            assert!(r.ids_made >= r.ids);
            assert_eq!(r.rollback_events, 2, "{}", r.name);
        }
        assert!(one.exhaustion_waits > four.exhaustion_waits);
        assert!(
            one.p99_us > 10 * four.p99_us,
            "{} vs {}",
            one.p99_us,
            four.p99_us
        );
        // One node is capped by its sequence (a 10 ms window can catch the
        // first IDs of an 11th millisecond, hence the 1%).
        assert!(
            one.peak_ids_per_s <= 256_000 * 101 / 100,
            "{}",
            one.peak_ids_per_s
        );
        assert!(four.peak_ids_per_s > one.peak_ids_per_s);
        assert!(
            one.failed > 0,
            "a 30 ms step on the only node refuses requests"
        );
        assert_eq!(four.failed, 0, "with four nodes the retry finds another");
        assert!(four.retries > 0);
    }

    /// The bug: the hot client's datacenter was drawn again for every
    /// request, so sticky routing had it on two nodes with half the load
    /// each, and the table showed a fraction of the real damage.
    #[test]
    fn a_sticky_hot_client_lands_on_one_node_with_all_its_requests() {
        let r = simulate(&small("sticky", vec![4, 4], Policy::Sticky));
        assert!(r.busiest_node_pct >= 40, "{}%", r.busiest_node_pct);
        let r = simulate(&small("by load", vec![4, 4], Policy::LeastLoaded));
        assert!(r.busiest_node_pct < 25, "{}%", r.busiest_node_pct);
    }

    #[test]
    fn simulation_is_deterministic() {
        let c = small("4", vec![2, 2], Policy::Sticky);
        assert_eq!(simulate(&c), simulate(&c));
    }

    #[test]
    fn metric_value_reads_prometheus_lines() {
        let t = "# TYPE x counter\nx{a=\"1\"} 5\nx_count 7\n";
        assert_eq!(metric_value(t, "x{a=\"1\"}"), Some(5));
        assert_eq!(metric_value(t, "x_count"), Some(7));
        assert_eq!(metric_value(t, "y"), None);
    }
}
