//! Geo routing: which region a client is sent to.
//!
//! This is the job of a latency- or geo-based DNS service, an anycast
//! address or a global load balancer. The lesson models the parts that
//! decide failover time:
//!
//! * **Policy.** [`Policy::Latency`] sends each location to the healthy
//!   region with the lowest round trip. [`Policy::Failover`] sends everyone
//!   to one primary region and only uses the others when it is unhealthy
//!   (active-passive routing on top of active-active data).
//! * **Health checks.** A checker outside the regions probes each one every
//!   `probe_interval_us`. `fail_after` failures in a row mark it unhealthy;
//!   `ok_after` successes mark it healthy again. Detection therefore takes
//!   between `(fail_after - 1)` and `fail_after` probe intervals.
//! * **Readiness gate.** A recovering region reports healthy only once its
//!   replication backlog is drained (see [`crate::geo`]), so failback never
//!   sends users to a region that would answer with old data.
//! * **Drain.** An operator can take a region out of rotation on purpose
//!   (planned evacuation).
//! * **DNS TTL.** Clients cache the answer for `dns_ttl_us`, so for up to
//!   one TTL after the router changes its mind, cached clients still go to
//!   the old region. Detection time plus TTL is the routing part of RTO.
//!
//! Author: Animesh Kumar Dubey

use crate::net::CLIENT_ONE_WAY_US;
use crate::store::N;

/// How the router picks a region.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Policy {
    /// Lowest-latency healthy region for the client's location.
    Latency,
    /// Always this region while healthy, then the nearest healthy one.
    Failover {
        /// The primary region.
        primary: usize,
    },
}

/// Router settings.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RouterConfig {
    /// The policy.
    pub policy: Policy,
    /// Time between probes of each region.
    pub probe_interval_us: u64,
    /// Failed probes in a row before a region is unhealthy.
    pub fail_after: u32,
    /// Good probes in a row before an unhealthy region is healthy again.
    pub ok_after: u32,
    /// How long a client caches the router's answer.
    pub dns_ttl_us: u64,
}

impl Default for RouterConfig {
    fn default() -> Self {
        RouterConfig {
            policy: Policy::Latency,
            probe_interval_us: 1_000_000,
            fail_after: 3,
            ok_after: 2,
            dns_ttl_us: 5_000_000,
        }
    }
}

/// What the health checker knows about one region.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Health {
    /// In rotation (healthy and not drained).
    pub healthy: bool,
    /// Failed probes in a row.
    pub fails: u32,
    /// Good probes in a row.
    pub oks: u32,
    /// When `healthy` last changed.
    pub since_us: u64,
    /// Taken out of rotation by an operator.
    pub drained: bool,
}

/// The router: health state per region and the clients' DNS caches.
#[derive(Debug, Clone)]
pub struct Router {
    cfg: RouterConfig,
    health: [Health; N],
    // Per client location: (region, expires_at).
    cache: [Option<(usize, u64)>; N],
    /// Probes sent.
    pub probes: u64,
    /// State changes (healthy to unhealthy or back), with time and region.
    pub changes: Vec<(u64, usize, bool)>,
}

impl Router {
    /// A router with every region healthy.
    pub fn new(cfg: RouterConfig) -> Self {
        Router {
            cfg,
            health: [Health {
                healthy: true,
                fails: 0,
                oks: 0,
                since_us: 0,
                drained: false,
            }; N],
            cache: [None; N],
            probes: 0,
            changes: Vec::new(),
        }
    }

    /// The settings.
    pub fn config(&self) -> RouterConfig {
        self.cfg
    }

    /// Change the policy (takes effect as caches expire).
    pub fn set_policy(&mut self, p: Policy) {
        self.cfg.policy = p;
    }

    /// The health of `region`.
    pub fn health(&self, region: usize) -> Health {
        self.health[region]
    }

    /// Is `region` in rotation?
    pub fn in_rotation(&self, region: usize) -> bool {
        self.health[region].healthy && !self.health[region].drained
    }

    /// Record one probe result. Returns `Some(new_state)` when the region's
    /// health changed.
    pub fn probe(&mut self, region: usize, ok: bool, now_us: u64) -> Option<bool> {
        self.probes += 1;
        let h = &mut self.health[region];
        if ok {
            h.oks += 1;
            h.fails = 0;
        } else {
            h.fails += 1;
            h.oks = 0;
        }
        let flip = if h.healthy && h.fails >= self.cfg.fail_after {
            Some(false)
        } else if !h.healthy && h.oks >= self.cfg.ok_after {
            Some(true)
        } else {
            None
        };
        if let Some(s) = flip {
            h.healthy = s;
            h.since_us = now_us;
            self.changes.push((now_us, region, s));
        }
        flip
    }

    /// Take a region out of rotation (or put it back).
    pub fn set_drained(&mut self, region: usize, drained: bool) {
        self.health[region].drained = drained;
    }

    /// The region the policy picks for `loc`, skipping `exclude`. If no
    /// region is in rotation it fails open to the nearest one not excluded
    /// (sending traffic somewhere beats answering nothing).
    pub fn choose(&self, loc: usize, exclude: &[usize]) -> Option<usize> {
        let mut order: Vec<usize> = (0..N).collect();
        order.sort_by_key(|&r| (CLIENT_ONE_WAY_US[loc][r], r));
        if let Policy::Failover { primary } = self.cfg.policy {
            order.retain(|&r| r != primary);
            order.insert(0, primary);
        }
        order
            .iter()
            .copied()
            .find(|r| !exclude.contains(r) && self.in_rotation(*r))
            .or_else(|| order.into_iter().find(|r| !exclude.contains(r)))
    }

    /// What a client at `loc` resolves at `now_us`: the cached answer while
    /// its TTL lasts, else a fresh [`Router::choose`].
    pub fn resolve(&mut self, loc: usize, now_us: u64) -> usize {
        if let Some((r, exp)) = self.cache[loc] {
            if now_us < exp {
                return r;
            }
        }
        let r = self.choose(loc, &[]).expect("at least one region");
        self.cache[loc] = Some((r, now_us + self.cfg.dns_ttl_us));
        r
    }

    /// Forget every cached answer (a client that restarts, or a test).
    pub fn flush_caches(&mut self) {
        self.cache = [None; N];
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn latency_policy_picks_the_nearest_healthy_region() {
        let mut r = Router::new(RouterConfig::default());
        assert_eq!(
            (r.choose(0, &[]), r.choose(1, &[]), r.choose(2, &[])),
            (Some(0), Some(1), Some(2))
        );
        // us-east fails three probes: us clients go to eu-west (42 ms), not
        // ap-south (98 ms).
        assert_eq!(r.probe(2, false, 1), None);
        assert_eq!(r.probe(2, false, 2), None);
        assert_eq!(r.probe(2, false, 3), Some(false));
        assert_eq!(r.choose(2, &[]), Some(1));
        assert_eq!(r.choose(2, &[1]), Some(0));
        // Two good probes bring it back.
        assert_eq!(r.probe(2, true, 4), None);
        assert_eq!(r.probe(2, true, 5), Some(true));
        assert_eq!(r.choose(2, &[]), Some(2));
        assert_eq!(r.changes, vec![(3, 2, false), (5, 2, true)]);
        assert_eq!(r.probes, 5);
    }

    #[test]
    fn failover_policy_and_drain() {
        let mut r = Router::new(RouterConfig {
            policy: Policy::Failover { primary: 2 },
            ..RouterConfig::default()
        });
        assert_eq!(r.choose(0, &[]), Some(2));
        r.set_drained(2, true);
        assert!(!r.in_rotation(2));
        assert_eq!(r.choose(0, &[]), Some(0));
        r.set_drained(2, false);
        r.set_policy(Policy::Latency);
        assert_eq!(r.choose(0, &[]), Some(0));
    }

    #[test]
    fn nothing_in_rotation_fails_open_and_dns_caches_for_a_ttl() {
        let mut r = Router::new(RouterConfig {
            fail_after: 1,
            ..RouterConfig::default()
        });
        assert_eq!(r.resolve(2, 0), 2);
        for g in 0..N {
            r.probe(g, false, 10);
        }
        assert_eq!(r.choose(2, &[]), Some(2), "fail open to the nearest");
        assert_eq!(r.choose(2, &[0, 1, 2]), None);
        r.probe(2, true, 11);
        r.probe(2, true, 12);
        r.probe(1, true, 11);
        r.probe(1, true, 12);
        r.set_drained(2, true);
        assert_eq!(r.resolve(2, 4_999_999), 2, "cached");
        assert_eq!(r.resolve(2, 5_000_000), 1, "expired: re-resolved");
        r.flush_caches();
        r.set_drained(2, false);
        assert_eq!(r.resolve(2, 5_000_001), 2);
        assert!(!r.health(2).drained);
        assert_eq!(r.config().dns_ttl_us, 5_000_000);
    }
}
