//! Capacity planning for an active-active deployment: how big each region
//! must be so that it can absorb a failed neighbour's traffic, and what the
//! cross-region replication traffic costs.
//!
//! The rule is simple and often forgotten: when a region fails, its users
//! do not disappear, they arrive at the next nearest region. So a region is
//! sized for its own peak plus the largest peak that fails over to it,
//! at the utilisation you are willing to run at. Sizing each region for its
//! own peak only ("N" instead of "N+1") is cheaper every day and turns a
//! one-region outage into a two-region outage (the survivor overloads).
//!
//! Every number here is computed, not typed: the README tables and
//! `tests/regression/golden/loadtest.json` come from these functions.
//!
//! Author: Animesh Kumar Dubey

use crate::net::{nearest, CLIENT_ONE_WAY_US};
use crate::store::N;

/// A deployment to size.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Deployment {
    /// Peak requests per second over all regions.
    pub peak_rps: f64,
    /// Share of the traffic whose users are nearest each region.
    pub share: [f64; N],
    /// Fraction of requests that write.
    pub write_fraction: f64,
    /// Requests per second one node serves at 100% busy.
    pub node_rps: f64,
    /// Highest utilisation to plan for (headroom for bursts and queueing).
    pub target_util: f64,
    /// Bytes on the wire per replicated write (key, value, headers).
    pub bytes_per_write: f64,
    /// Records stored (every region holds a full copy).
    pub records: f64,
    /// Bytes per stored record, with indexes and overhead.
    pub bytes_per_record: f64,
    /// Price of one GB sent between regions, in dollars.
    pub dollars_per_gb: f64,
}

/// The plan for one region.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RegionPlan {
    /// Its own peak.
    pub own_rps: f64,
    /// Own peak plus the largest neighbour that fails over to it.
    pub worst_rps: f64,
    /// The region whose failure is that worst case (`None` if none maps
    /// here).
    pub absorbs: Option<usize>,
    /// Nodes for its own peak at the target utilisation.
    pub nodes_n: u64,
    /// Nodes for the worst case at the target utilisation.
    pub nodes_n_plus_1: u64,
    /// Utilisation on a normal day with `nodes_n_plus_1`.
    pub normal_util: f64,
}

/// The whole plan.
#[derive(Debug, Clone, PartialEq)]
pub struct Plan {
    /// Per region.
    pub regions: Vec<RegionPlan>,
    /// Nodes in total, sized per region for its own peak.
    pub total_nodes_n: u64,
    /// Nodes in total, sized to absorb a failed neighbour.
    pub total_nodes_n_plus_1: u64,
    /// Writes per second (peak).
    pub writes_per_s: f64,
    /// Cross-region replication bytes per second (every write goes to the
    /// other two regions).
    pub replication_bytes_per_s: f64,
    /// Cross-region GB per month at the average rate (peak / 3).
    pub replication_gb_per_month: f64,
    /// Dollars per month for that transfer.
    pub replication_dollars_per_month: f64,
    /// Storage per region (full copy), GB.
    pub storage_gb_per_region: f64,
}

/// Where location `loc`'s users go when their nearest region fails: the
/// next nearest region.
pub fn failover_target(loc: usize) -> usize {
    let home = nearest(loc);
    (0..N)
        .filter(|&r| r != home)
        .min_by_key(|&r| (CLIENT_ONE_WAY_US[loc][r], r))
        .expect("another region")
}

/// Average-to-peak divisor used for monthly totals.
pub const PEAK_FACTOR: f64 = 3.0;

/// Size a deployment.
pub fn plan(d: &Deployment) -> Plan {
    let own: Vec<f64> = d.share.iter().map(|s| s * d.peak_rps).collect();
    let per_node = d.node_rps * d.target_util;
    let mut regions = Vec::new();
    for r in 0..N {
        let mut absorbs = None;
        let mut extra = 0.0;
        for (loc, &o) in own.iter().enumerate() {
            if nearest(loc) != r && failover_target(loc) == r && o > extra {
                extra = o;
                absorbs = Some(loc);
            }
        }
        let worst = own[r] + extra;
        let nodes_n = (own[r] / per_node).ceil() as u64;
        let nodes_n_plus_1 = (worst / per_node).ceil() as u64;
        regions.push(RegionPlan {
            own_rps: own[r],
            worst_rps: worst,
            absorbs,
            nodes_n,
            nodes_n_plus_1,
            normal_util: own[r] / (nodes_n_plus_1 as f64 * d.node_rps),
        });
    }
    let writes = d.peak_rps * d.write_fraction;
    let repl = writes * d.bytes_per_write * (N as f64 - 1.0);
    let gb_month = repl / PEAK_FACTOR * 86_400.0 * 30.0 / 1e9;
    Plan {
        total_nodes_n: regions.iter().map(|r| r.nodes_n).sum(),
        total_nodes_n_plus_1: regions.iter().map(|r| r.nodes_n_plus_1).sum(),
        regions,
        writes_per_s: writes,
        replication_bytes_per_s: repl,
        replication_gb_per_month: gb_month,
        replication_dollars_per_month: gb_month * d.dollars_per_gb,
        storage_gb_per_region: d.records * d.bytes_per_record / 1e9,
    }
}

/// The lesson's example: a large consumer service (see the README).
pub fn example() -> Deployment {
    Deployment {
        peak_rps: 600_000.0,
        share: [0.25, 0.35, 0.40],
        write_fraction: 0.10,
        node_rps: 5_000.0,
        target_util: 0.6,
        bytes_per_write: 1_000.0,
        records: 2e9,
        bytes_per_record: 1_500.0,
        dollars_per_gb: 0.02,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn failover_goes_to_the_next_nearest_region() {
        // india -> eu-west (62 ms beats 98), europe -> us-east, us -> eu-west.
        assert_eq!(
            (failover_target(0), failover_target(1), failover_target(2)),
            (1, 2, 1)
        );
    }

    #[test]
    fn n_plus_1_sizing_covers_the_worst_neighbour() {
        let p = plan(&example());
        // eu-west absorbs the larger of india (150k) and us (240k).
        let eu = p.regions[1];
        assert_eq!(
            (eu.own_rps, eu.worst_rps, eu.absorbs),
            (210_000.0, 450_000.0, Some(2))
        );
        assert_eq!((eu.nodes_n, eu.nodes_n_plus_1), (70, 150));
        // ap-south absorbs nobody (nobody fails over to it).
        assert_eq!(p.regions[0].absorbs, None);
        assert_eq!(p.regions[0].nodes_n, p.regions[0].nodes_n_plus_1);
        assert!(p.total_nodes_n_plus_1 > p.total_nodes_n);
        for r in &p.regions {
            assert!(r.normal_util <= 0.6 + 1e-9);
        }
        // 60k writes/s * 1 KB * 2 peers = 120 MB/s at peak.
        assert_eq!(p.writes_per_s, 60_000.0);
        assert_eq!(p.replication_bytes_per_s, 120_000_000.0);
        assert!((p.replication_gb_per_month - 103_680.0).abs() < 1e-6);
        assert!((p.replication_dollars_per_month - 2_073.6).abs() < 1e-6);
        assert_eq!(p.storage_gb_per_region, 3_000.0);
    }
}
