//! What a sidecar costs, and the per-pod sidecar against a node proxy
//! (Istio's ambient mode).
//!
//! Three costs grow with the number of pods:
//!
//! * **Latency per hop.** A call from one pod to another crosses the
//!   caller's sidecar (outbound) and the callee's sidecar (inbound): two
//!   proxy traversals per hop, each parsing HTTP, routing, and doing the
//!   (m)TLS work. [`simulate_overhead`] draws traversal costs on a virtual
//!   clock and measures the added latency of 1 and 3 hops at p50, p95 and
//!   p99. Tails compound: a rare stall in any of six traversals shows up in
//!   the p99 of a 3-hop call.
//! * **Memory per pod.** Every sidecar holds its own copy of the config.
//!   Without scoping that is the whole mesh, so memory per pod grows with
//!   the mesh, and fleet memory with pods x mesh size
//!   ([`memory_per_proxy_mb`]).
//! * **Config fan-out.** Every change is pushed to every affected proxy
//!   (see [`crate::controlplane`] and the rollout simulation in
//!   [`crate::sim`]).
//!
//! A node proxy (one L4 proxy per node, plus an L7 "waypoint" proxy per
//! service only where L7 features are needed) divides the proxy count by
//! the pods per node, at the price of a shared proxy: a crash, an upgrade or
//! a noisy pod affects every pod on the node, and the node proxy holds the
//! keys of all of them. [`compare_topologies`] puts numbers on both.
//!
//! The traversal costs and memory figures here are **model inputs**, chosen
//! to be in the range that public mesh benchmarks report (a few hundred
//! microseconds per L7 traversal, tens of megabytes per proxy), not
//! measurements of a particular product. The real HTTP run in `make
//! load-test` measures this lesson's own proxy on loopback.
//!
//! Author: Animesh Kumar Dubey

use crate::metrics::Histogram;
use crate::rng::{round_to, SplitMix64};

/// The cost of one trip through a proxy, in microseconds:
/// `fixed + Exp(mean)`, plus with probability `stall_p` an extra
/// `Exp(stall_mean)` (CPU throttling under a tight CPU limit, a busy node).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Traversal {
    /// Name for reports.
    pub name: &'static str,
    /// Fixed part.
    pub fixed_us: f64,
    /// Mean of the exponential part.
    pub mean_us: f64,
    /// Probability of a stall.
    pub stall_p: f64,
    /// Mean of a stall.
    pub stall_mean_us: f64,
}

impl Traversal {
    /// An L7 proxy (HTTP parsing, routing, retries, mTLS): a sidecar or a
    /// waypoint.
    pub const L7: Traversal = Traversal {
        name: "L7 proxy",
        fixed_us: 150.0,
        mean_us: 100.0,
        stall_p: 0.005,
        stall_mean_us: 3_000.0,
    };
    /// An L4 node proxy (mTLS tunnel, no HTTP parsing).
    pub const L4: Traversal = Traversal {
        name: "L4 node proxy",
        fixed_us: 40.0,
        mean_us: 20.0,
        stall_p: 0.002,
        stall_mean_us: 1_000.0,
    };

    /// One draw.
    pub fn sample(&self, rng: &mut SplitMix64) -> f64 {
        let mut v = self.fixed_us + rng.exp(self.mean_us);
        if rng.chance(self.stall_p) {
            v += rng.exp(self.stall_mean_us);
        }
        v
    }
}

/// How traffic between two pods is proxied.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Mode {
    /// A sidecar in every pod: 2 L7 traversals per hop.
    Sidecar,
    /// A node proxy on each node: 2 L4 traversals per hop.
    NodeL4,
    /// Node proxies plus a waypoint for the callee: 2 L4 + 1 L7 traversal
    /// and one extra network hop (100 us) per hop.
    NodeWithWaypoint,
}

impl Mode {
    /// Name for reports.
    pub fn as_str(self) -> &'static str {
        match self {
            Mode::Sidecar => "per-pod sidecar (L7)",
            Mode::NodeL4 => "node proxy (L4 only)",
            Mode::NodeWithWaypoint => "node proxy + waypoint (L7)",
        }
    }

    /// Added latency of one hop, in microseconds.
    pub fn hop_us(self, rng: &mut SplitMix64) -> f64 {
        match self {
            Mode::Sidecar => Traversal::L7.sample(rng) + Traversal::L7.sample(rng),
            Mode::NodeL4 => Traversal::L4.sample(rng) + Traversal::L4.sample(rng),
            Mode::NodeWithWaypoint => {
                Traversal::L4.sample(rng)
                    + Traversal::L4.sample(rng)
                    + Traversal::L7.sample(rng)
                    + 100.0
            }
        }
    }
}

/// Added latency percentiles.
#[derive(Debug, Clone, PartialEq)]
pub struct Overhead {
    /// The mode.
    pub mode: &'static str,
    /// Hops in the call chain.
    pub hops: u32,
    /// p50, p95, p99 in milliseconds (3 decimals).
    pub p50_ms: f64,
    /// p95.
    pub p95_ms: f64,
    /// p99.
    pub p99_ms: f64,
}

/// `requests` calls through a chain of `hops` hops; the added latency of
/// each is the sum of its traversals (everything else is the same with or
/// without the proxies, so it cancels out).
pub fn simulate_overhead(mode: Mode, hops: u32, requests: u32, seed: u64) -> Overhead {
    let mut rng = SplitMix64::new(seed);
    let h = Histogram::fine_us();
    for _ in 0..requests {
        let total: f64 = (0..hops).map(|_| mode.hop_us(&mut rng)).sum();
        h.observe(total.round() as u64);
    }
    let ms = |q: f64| round_to(h.quantile(q) / 1_000.0, 3);
    Overhead {
        mode: mode.as_str(),
        hops,
        p50_ms: ms(0.50),
        p95_ms: ms(0.95),
        p99_ms: ms(0.99),
    }
}

/// Memory of one proxy: a base (binary, buffers, stats) plus the parsed
/// config, taken as `config_bytes` x 5 (parsed objects are several times the
/// size of their encoding), plus 0.5 MB per workload whose keys it holds.
pub fn memory_per_proxy_mb(base_mb: f64, config_bytes: usize, workloads: u32) -> f64 {
    round_to(
        base_mb + config_bytes as f64 * 5.0 / 1e6 + 0.5 * workloads as f64,
        1,
    )
}

/// Inputs of [`compare_topologies`].
#[derive(Debug, Clone, PartialEq)]
pub struct Fleet {
    /// Pods in the mesh.
    pub pods: u32,
    /// Nodes they run on.
    pub nodes: u32,
    /// Services (each needs a waypoint in L7 node mode, 2 replicas).
    pub services: u32,
    /// Services that need L7 features (retries, outlier detection, L7
    /// metrics): only these get waypoints.
    pub l7_services: u32,
    /// Encoded config of the whole mesh.
    pub full_config_bytes: usize,
    /// Encoded config of one pod's scope (what it calls).
    pub scoped_config_bytes: usize,
    /// Encoded size of one endpoint change (a delta).
    pub delta_bytes: usize,
    /// Pods whose service calls the popular service (the receivers of its
    /// change when config is scoped).
    pub popular_callers: u32,
}

/// One topology's numbers.
#[derive(Debug, Clone, PartialEq)]
pub struct TopologyRow {
    /// Name.
    pub name: &'static str,
    /// Proxies in the fleet.
    pub proxies: u32,
    /// Memory per proxy (MB).
    pub mb_per_proxy: f64,
    /// Fleet memory (GB).
    pub fleet_gb: f64,
    /// Memory per pod (MB): fleet / pods.
    pub mb_per_pod: f64,
    /// Proxies that receive a change to a popular service.
    pub push_receivers: u32,
    /// Bytes the control plane sends for that change (incremental).
    pub push_kb: f64,
    /// Pods that lose traffic if one proxy crashes or restarts.
    pub blast_radius_pods: u32,
    /// Pods restarted to upgrade the proxy.
    pub upgrade_restarts_pods: u32,
    /// Workload keys held by one proxy.
    pub keys_per_proxy: u32,
    /// Per-pod L7 features (retries, outlier detection, per-route metrics).
    pub l7_everywhere: bool,
}

/// Per-pod sidecars (whole mesh config and scoped), a node proxy alone, and
/// a node proxy with waypoints for the L7 services.
pub fn compare_topologies(f: &Fleet) -> Vec<TopologyRow> {
    let per_node = f.pods / f.nodes;
    let row = |name, proxies: u32, mb: f64, receivers: u32, blast, upgrade, keys, l7| TopologyRow {
        name,
        proxies,
        mb_per_proxy: mb,
        fleet_gb: round_to(proxies as f64 * mb / 1_000.0, 2),
        mb_per_pod: round_to(proxies as f64 * mb / f.pods as f64, 1),
        push_receivers: receivers,
        push_kb: round_to(receivers as f64 * f.delta_bytes as f64 / 1_000.0, 1),
        blast_radius_pods: blast,
        upgrade_restarts_pods: upgrade,
        keys_per_proxy: keys,
        l7_everywhere: l7,
    };
    let sidecar_full = memory_per_proxy_mb(40.0, f.full_config_bytes, 1);
    let sidecar_scoped = memory_per_proxy_mb(40.0, f.scoped_config_bytes, 1);
    // A node proxy holds L4 config (endpoints of the whole mesh, no routes):
    // taken as half the full config, and the keys of its node's pods.
    let node = memory_per_proxy_mb(15.0, f.full_config_bytes / 2, per_node);
    let waypoint = memory_per_proxy_mb(40.0, f.full_config_bytes, 0);
    let waypoints = 2 * f.l7_services;
    vec![
        row(
            "per-pod sidecar, whole mesh config",
            f.pods,
            sidecar_full,
            f.pods,
            1,
            f.pods,
            1,
            true,
        ),
        row(
            "per-pod sidecar, scoped config",
            f.pods,
            sidecar_scoped,
            f.popular_callers,
            1,
            f.pods,
            1,
            true,
        ),
        row(
            "node proxy (L4 only)",
            f.nodes,
            node,
            f.nodes,
            per_node,
            0,
            per_node,
            false,
        ),
        TopologyRow {
            mb_per_pod: round_to(
                (f.nodes as f64 * node + waypoints as f64 * waypoint) / f.pods as f64,
                1,
            ),
            fleet_gb: round_to(
                (f.nodes as f64 * node + waypoints as f64 * waypoint) / 1_000.0,
                2,
            ),
            push_kb: round_to(
                (f.nodes + waypoints) as f64 * f.delta_bytes as f64 / 1_000.0,
                1,
            ),
            ..row(
                "node proxy + waypoints for L7 services",
                f.nodes + waypoints,
                node,
                f.nodes + waypoints,
                per_node,
                0,
                per_node,
                true,
            )
        },
    ]
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn traversal_samples_have_the_modelled_mean() {
        let mut rng = SplitMix64::new(9);
        let n = 200_000;
        let mean: f64 = (0..n).map(|_| Traversal::L7.sample(&mut rng)).sum::<f64>() / n as f64;
        // 150 + 100 + 0.005 x 3,000 = 265 us.
        assert!((mean - 265.0).abs() < 5.0, "{mean}");
    }

    #[test]
    fn tails_compound_over_hops_and_node_proxies_add_less() {
        let one = simulate_overhead(Mode::Sidecar, 1, 50_000, 1);
        let three = simulate_overhead(Mode::Sidecar, 3, 50_000, 1);
        let l4 = simulate_overhead(Mode::NodeL4, 1, 50_000, 1);
        let wp = simulate_overhead(Mode::NodeWithWaypoint, 1, 50_000, 1);
        assert!(one.p50_ms > 0.4 && one.p50_ms < 0.6, "{one:?}");
        assert!(three.p50_ms > 2.5 * one.p50_ms && three.p99_ms > three.p95_ms);
        assert!(l4.p99_ms < one.p50_ms, "{l4:?}");
        assert!(wp.p50_ms > l4.p50_ms && wp.p50_ms < one.p50_ms, "{wp:?}");
        assert_eq!(
            simulate_overhead(Mode::Sidecar, 1, 1_000, 3),
            simulate_overhead(Mode::Sidecar, 1, 1_000, 3)
        );
    }

    #[test]
    fn topology_numbers_add_up() {
        let f = Fleet {
            pods: 1_000,
            nodes: 50,
            services: 100,
            l7_services: 10,
            full_config_bytes: 100_000,
            scoped_config_bytes: 5_000,
            delta_bytes: 1_000,
            popular_callers: 600,
        };
        let rows = compare_topologies(&f);
        assert_eq!(rows.len(), 4);
        assert_eq!(memory_per_proxy_mb(40.0, 100_000, 1), 41.0);
        assert_eq!(rows[0].fleet_gb, 41.0);
        assert_eq!(
            (
                rows[1].mb_per_proxy,
                rows[1].push_kb,
                rows[1].push_receivers
            ),
            (40.5, 600.0, 600)
        );
        assert_eq!(
            (
                rows[2].proxies,
                rows[2].blast_radius_pods,
                rows[2].keys_per_proxy
            ),
            (50, 20, 20)
        );
        assert_eq!(rows[2].mb_per_proxy, 25.3);
        assert_eq!(rows[3].proxies, 70);
        assert!(rows[3].fleet_gb > rows[2].fleet_gb && rows[3].fleet_gb < rows[1].fleet_gb);
        assert!(!rows[2].l7_everywhere && rows[3].l7_everywhere);
    }
}
