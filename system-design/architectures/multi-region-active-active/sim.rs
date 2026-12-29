//! The `make load-test` simulation: three regions under a realistic mixed
//! workload with a region outage in the middle, on the virtual clock.
//!
//! Users live near one region (25% india, 35% europe, 40% us); a user's
//! requests usually come from home and sometimes (5%) from another
//! location (travel, a VPN, a mobile network that exits elsewhere).
//! Requests arrive as a Poisson process; users and posts are picked with a
//! Zipf skew, so some users and one post are hot. The mix: read your
//! profile, write your profile, like a post (a counter every region writes
//! to at once), read a post's likes. Every client keeps a session token.
//!
//! In the middle of the run us-east crashes and comes back 20 s later. The
//! report says what each configuration did: availability per phase,
//! latency local and cross-region, lost updates, read-your-writes
//! violations, replication lag and backlog, the data the crash put at risk
//! (RPO), how long routing took to recover (RTO), catch-up and failback.
//!
//! The same function drives the golden file `loadtest.json`, so the README
//! table is checked by a regression test.
//!
//! Author: Animesh Kumar Dubey

use crate::geo::{Config, Geo, Op, OpResult, Outcome, Request, Strategy};
use crate::metrics::Histogram;
use crate::net::nearest;
use crate::rng::{hash_str, SplitMix64, Zipf};
use crate::session::VersionVector;
use crate::store::N;
use std::collections::BTreeMap;

/// The workload.
#[derive(Debug, Clone, PartialEq)]
pub struct Workload {
    /// Length of the arrival period.
    pub duration_us: u64,
    /// Requests per second over all locations.
    pub rate_per_s: f64,
    /// Share of users (and traffic) per location.
    pub share: [f64; N],
    /// Users.
    pub users: usize,
    /// Zipf exponent over users within a location.
    pub user_zipf_s: f64,
    /// Posts that get likes.
    pub posts: usize,
    /// Zipf exponent over posts.
    pub post_zipf_s: f64,
    /// Fractions: read profile, write profile, like, read likes.
    pub mix: [f64; 4],
    /// Share of requests made away from the user's home location.
    pub roam: f64,
    /// A region crash: (region, start, end).
    pub outage: Option<(usize, u64, u64)>,
    /// Move the failed-over groups back home this long after recovery
    /// (home strategy only).
    pub move_back_after_us: u64,
    /// Seed of the workload generator.
    pub seed: u64,
}

impl Workload {
    /// The lesson's workload: 600 req/s for 60 s, us-east down from 20 s
    /// to 40 s.
    pub fn standard() -> Self {
        Workload {
            duration_us: 60_000_000,
            rate_per_s: 600.0,
            share: [0.25, 0.35, 0.40],
            users: 3_000,
            user_zipf_s: 0.9,
            posts: 200,
            post_zipf_s: 1.1,
            mix: [0.55, 0.15, 0.20, 0.10],
            roam: 0.05,
            outage: Some((2, 20_000_000, 40_000_000)),
            move_back_after_us: 5_000_000,
            seed: 2026,
        }
    }
}

/// Latency percentiles, microseconds.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct Pcts {
    /// Samples.
    pub count: u64,
    /// p50.
    pub p50: u64,
    /// p95.
    pub p95: u64,
    /// p99.
    pub p99: u64,
}

fn pcts(h: &Histogram) -> Pcts {
    let (p50, p95, p99) = h.percentiles();
    Pcts {
        count: h.count(),
        p50,
        p95,
        p99,
    }
}

/// Requests and how many were answered.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct Avail {
    /// Requests.
    pub requests: u64,
    /// Answered (ok, not found, conflict).
    pub answered: u64,
}

impl Avail {
    fn add(&mut self, ok: bool) {
        self.requests += 1;
        if ok {
            self.answered += 1;
        }
    }

    /// Answered share in percent.
    pub fn pct(&self) -> f64 {
        if self.requests == 0 {
            100.0
        } else {
            self.answered as f64 * 100.0 / self.requests as f64
        }
    }
}

/// Everything one run measured.
#[derive(Debug, Clone, PartialEq)]
pub struct SimReport {
    /// Configuration name.
    pub name: String,
    /// Strategy.
    pub strategy: Strategy,
    /// Workers per region.
    pub workers: [usize; N],
    /// Requests by outcome label.
    pub outcomes: BTreeMap<&'static str, u64>,
    /// All requests.
    pub all: Avail,
    /// Before the outage.
    pub before: Avail,
    /// During the outage, every location.
    pub during: Avail,
    /// During the outage, clients of the failed region.
    pub during_failed_region_clients: Avail,
    /// After the outage.
    pub after: Avail,
    /// Latency of answered requests.
    pub latency: Pcts,
    /// Answered locally (nearest region, first attempt, no hop).
    pub local: Pcts,
    /// Answered after a cross-region hop or a failover.
    pub remote: Pcts,
    /// Answered writes.
    pub writes: Pcts,
    /// Increments acknowledged.
    pub increments_acked: u64,
    /// Acknowledged increments missing from the final counters.
    pub lost_increments: u64,
    /// Increments a counter holds beyond the acknowledged ones: writes that
    /// were applied although the client was told "timeout". Counted apart,
    /// per post, so that they cannot hide a lost one in the total.
    pub unacked_increments: u64,
    /// Reads that missed the reader's own earlier acknowledged write.
    pub ryw_violations: u64,
    /// Of those, reads whose missing write was stranded in the crashed
    /// region.
    pub ryw_violations_stranded: u64,
    /// Session tokens reset because the region holding the writes was down.
    pub session_resets: u64,
    /// Reads that waited for replication to satisfy a token.
    pub session_waits: u64,
    /// Replication lag (commit to apply) before the outage.
    pub replication_lag_normal: Pcts,
    /// Replication lag of every applied entry, the outage included.
    pub replication_lag: Pcts,
    /// Largest backlog on any link (entries).
    pub max_backlog: u64,
    /// Acknowledged writes no other region had applied when it crashed.
    pub unreplicated_at_crash: u64,
    /// Writes that never left the crashed region (lost if it never
    /// returned).
    pub stranded: u64,
    /// From the oldest stranded write to the crash (RPO if lost), us.
    pub rpo_if_lost_us: u64,
    /// Home strategy: acknowledged writes voided by the failover fence.
    pub fenced_writes: u64,
    /// Home strategy: RPO of the failover, us.
    pub failover_rpo_us: u64,
    /// Health checks marked the region down this long after the crash.
    pub detect_us: u64,
    /// Last request that still paid a connect timeout, after the crash.
    pub routing_rto_us: u64,
    /// Requests that paid a connect timeout.
    pub connect_failures: u64,
    /// After recovery: time until the region's inbound backlog drained.
    pub catch_up_us: u64,
    /// After recovery: time until health checks put it back in rotation.
    pub failback_us: u64,
    /// Requests shed by full queues.
    pub shed: u64,
    /// Requests served per region.
    pub served: [u64; N],
    /// Last-writer-wins merges that discarded a value.
    pub lww_discards: u64,
    /// Cross-region bytes sent.
    pub cross_region_bytes: u64,
    /// Every region identical at the end.
    pub converged: bool,
    /// Keys that differ at the end.
    pub divergent_keys: u64,
}

struct UserWrites {
    // (sent at, acknowledged at, write number, region that made it)
    acked: Vec<(u64, u64, u64, usize)>,
}

/// Run `cfg` under `w`.
pub fn run(name: &str, cfg: Config, w: &Workload) -> SimReport {
    run_with(name, cfg, w).0
}

/// Run `cfg` under `w` and also return the regions as they ended (for
/// tests that look inside).
pub fn run_with(name: &str, cfg: Config, w: &Workload) -> (SimReport, Geo) {
    let strategy = cfg.strategy;
    let workers = cfg.workers;
    let mut g = Geo::new(cfg);
    let mut rng = SplitMix64::new(w.seed);
    // Users per location, by hash, in proportion to `share`.
    let mut by_loc: Vec<Vec<usize>> = vec![Vec::new(); N];
    let mut home_loc = vec![0usize; w.users];
    for u in 0..w.users {
        let x = (hash_str(&format!("user-{u}")) % 10_000) as f64 / 10_000.0;
        let mut acc = 0.0;
        let mut loc = N - 1;
        for (l, s) in w.share.iter().enumerate() {
            acc += s;
            if x < acc {
                loc = l;
                break;
            }
        }
        home_loc[u] = loc;
        by_loc[loc].push(u);
        g.assign_home(&format!("user:{u}"), nearest(loc));
    }
    let zipf_users: Vec<Zipf> = by_loc
        .iter()
        .map(|v| Zipf::new(v.len().max(1), w.user_zipf_s))
        .collect();
    let zipf_posts = Zipf::new(w.posts, w.post_zipf_s);
    let mut tokens = vec![VersionVector::new(); w.users];
    let mut writes: Vec<UserWrites> = (0..w.users)
        .map(|_| UserWrites { acked: Vec::new() })
        .collect();
    let mut write_no = vec![0u64; w.users];
    let mut inflight: BTreeMap<u64, usize> = BTreeMap::new();
    let mut likes_acked: BTreeMap<String, u64> = BTreeMap::new();

    let mut rep = SimReport {
        name: name.to_string(),
        strategy,
        workers,
        outcomes: BTreeMap::new(),
        all: Avail::default(),
        before: Avail::default(),
        during: Avail::default(),
        during_failed_region_clients: Avail::default(),
        after: Avail::default(),
        latency: Pcts::default(),
        local: Pcts::default(),
        remote: Pcts::default(),
        writes: Pcts::default(),
        increments_acked: 0,
        lost_increments: 0,
        unacked_increments: 0,
        ryw_violations: 0,
        ryw_violations_stranded: 0,
        session_resets: 0,
        session_waits: 0,
        replication_lag_normal: Pcts::default(),
        replication_lag: Pcts::default(),
        max_backlog: 0,
        unreplicated_at_crash: 0,
        stranded: 0,
        rpo_if_lost_us: 0,
        fenced_writes: 0,
        failover_rpo_us: 0,
        detect_us: 0,
        routing_rto_us: 0,
        connect_failures: 0,
        catch_up_us: 0,
        failback_us: 0,
        shed: 0,
        served: [0; N],
        lww_discards: 0,
        cross_region_bytes: 0,
        converged: false,
        divergent_keys: 0,
    };
    let (h_all, h_local, h_remote, h_writes) = (
        Histogram::fine_us(),
        Histogram::fine_us(),
        Histogram::fine_us(),
        Histogram::fine_us(),
    );
    let outage = w.outage;
    let mut crashed = false;
    let mut recovered = false;
    let mut moved_back = false;
    let original_home: Vec<String> = match outage {
        Some((r, _, _)) if strategy == Strategy::Home => {
            let mut v = g.directory().groups_at(r);
            for i in 0..crate::directory::SHARDS {
                let gname = format!("shard:{i}");
                if g.directory().group(&gname).home == r {
                    v.push(gname);
                }
            }
            v
        }
        _ => Vec::new(),
    };

    let handle = |g: &mut Geo,
                  res: OpResult,
                  u: usize,
                  rep: &mut SimReport,
                  tokens: &mut Vec<VersionVector>,
                  writes: &mut Vec<UserWrites>,
                  likes_acked: &mut BTreeMap<String, u64>| {
        *rep.outcomes.entry(res.outcome.as_str()).or_insert(0) += 1;
        let ok = res.outcome.answered();
        rep.all.add(ok);
        let phase = match outage {
            Some((_, s, _)) if res.start_us < s => &mut rep.before,
            Some((_, _, e)) if res.start_us < e => &mut rep.during,
            Some(_) => &mut rep.after,
            None => &mut rep.before,
        };
        phase.add(ok);
        if let Some((r, s, e)) = outage {
            if res.start_us >= s && res.start_us < e && nearest(res.from) == r {
                rep.during_failed_region_clients.add(ok);
            }
        }
        if ok {
            let l = res.latency_us();
            h_all.observe(l);
            if res.is_local() {
                h_local.observe(l);
            } else {
                h_remote.observe(l);
            }
            if res.kind != "get" {
                h_writes.observe(l);
            }
            tokens[u].merge(&res.token);
        }
        match (res.kind, res.outcome) {
            ("incr", Outcome::Ok) => {
                rep.increments_acked += 1;
                *likes_acked.entry(res.key.clone()).or_insert(0) += 1;
            }
            ("put", Outcome::Ok) => {
                let n: u64 = res
                    .value
                    .as_deref()
                    .and_then(|v| v.split('.').nth(1))
                    .and_then(|x| x.parse().ok())
                    .unwrap_or(0);
                let origin = res.write.map_or(0, |w| w.0);
                writes[u].acked.push((res.start_us, res.end_us, n, origin));
            }
            ("get", o) if res.key.ends_with(":profile") && o.answered() => {
                let seen: u64 = res
                    .value
                    .as_deref()
                    .and_then(|v| v.split('.').nth(1))
                    .and_then(|x| x.parse().ok())
                    .unwrap_or(0);
                // The write the read returned ends at `seen_end` (never, if
                // it was still in flight or is unknown). A violation is an
                // acknowledged write that started after that one ended and
                // finished before the read started: the read went back
                // before the user's own newer write. (Two writes of one
                // user that overlap in time may land in either order.)
                let seen_end = if seen == 0 {
                    0
                } else {
                    writes[u]
                        .acked
                        .iter()
                        .find(|w| w.2 == seen)
                        .map_or(u64::MAX, |w| w.1)
                };
                let missed = writes[u]
                    .acked
                    .iter()
                    .filter(|w| w.1 <= res.start_us && (seen_end == 0 || w.0 > seen_end))
                    .max_by_key(|w| w.2)
                    .copied();
                if let Some((_, t, _, origin)) = missed {
                    rep.ryw_violations += 1;
                    if let Some((r, s, _)) = outage {
                        if origin == r && t <= s && res.end_us >= s {
                            rep.ryw_violations_stranded += 1;
                        }
                    }
                }
            }
            ("get", o) if !o.answered() => {
                // A strict session failed because the region with the
                // user's writes is down: reset that part of the token
                // (accepting possibly stale reads) so the user is not
                // locked out until it returns.
                for r in 0..N {
                    if tokens[u].0[r] > 0 && !g.is_up(r) {
                        tokens[u].0[r] = 0;
                        rep.session_resets += 1;
                    }
                }
            }
            _ => {}
        }
    };

    let mut t = 0u64;
    loop {
        t += (rng.exp(1e6 / w.rate_per_s)) as u64 + 1;
        if t >= w.duration_us {
            break;
        }
        // Faults at their exact times.
        if let Some((r, s, e)) = outage {
            if !crashed && t >= s {
                g.run_until(s);
                rep.replication_lag_normal = pcts(&g.stats().lag);
                let c = g.crash(r);
                rep.unreplicated_at_crash = c.unreplicated;
                crashed = true;
            }
            if !recovered && t >= e {
                g.run_until(e);
                let (n, rpo) = g.stranded(r);
                rep.stranded = n;
                rep.rpo_if_lost_us = rpo;
                g.recover(r);
                recovered = true;
            }
            if recovered
                && !moved_back
                && strategy == Strategy::Home
                && t >= e + w.move_back_after_us
            {
                g.run_until(e + w.move_back_after_us);
                for grp in &original_home {
                    g.start_move(grp, r)
                        .expect("every region is up and connected again");
                }
                moved_back = true;
            }
        }
        g.run_until(t);
        for res in g.take_completed() {
            let u = inflight.remove(&res.id).expect("tracked");
            handle(
                &mut g,
                res,
                u,
                &mut rep,
                &mut tokens,
                &mut writes,
                &mut likes_acked,
            );
        }
        // The next request.
        let loc = {
            let x = rng.next_f64();
            let mut acc = 0.0;
            let mut l = N - 1;
            for (i, s) in w.share.iter().enumerate() {
                acc += s;
                if x < acc {
                    l = i;
                    break;
                }
            }
            l
        };
        let users = &by_loc[loc];
        let u = users[(zipf_users[loc].sample(&mut rng) - 1) as usize];
        let from = if rng.chance(w.roam) {
            (home_loc[u] + 1 + rng.below(N as u64 - 1) as usize) % N
        } else {
            home_loc[u]
        };
        let x = rng.next_f64();
        let op = if x < w.mix[0] {
            Op::Get {
                key: format!("user:{u}:profile"),
            }
        } else if x < w.mix[0] + w.mix[1] {
            write_no[u] += 1;
            Op::Put {
                key: format!("user:{u}:profile"),
                value: format!("{u}.{}", write_no[u]),
            }
        } else if x < w.mix[0] + w.mix[1] + w.mix[2] {
            Op::Incr {
                key: format!("post:{}:likes", zipf_posts.sample(&mut rng)),
                by: 1,
            }
        } else {
            Op::Get {
                key: format!("post:{}:likes", zipf_posts.sample(&mut rng)),
            }
        };
        let id = g.submit(Request::new(from, op).with_token(tokens[u]));
        inflight.insert(id, u);
    }
    // Let everything finish, then let replication settle.
    g.run_until(w.duration_us + 15_000_000);
    for res in g.take_completed() {
        let u = inflight.remove(&res.id).expect("tracked");
        handle(
            &mut g,
            res,
            u,
            &mut rep,
            &mut tokens,
            &mut writes,
            &mut likes_acked,
        );
    }
    assert!(inflight.is_empty(), "requests still in flight");
    rep.latency = pcts(&h_all);
    rep.local = pcts(&h_local);
    rep.remote = pcts(&h_remote);
    rep.writes = pcts(&h_writes);
    for (k, acked) in &likes_acked {
        let v: u64 = g.value(0, k).and_then(|v| v.parse().ok()).unwrap_or(0);
        rep.lost_increments += acked.saturating_sub(v);
        rep.unacked_increments += v.saturating_sub(*acked);
    }
    let s = g.stats();
    rep.session_waits = s.session_waits;
    rep.replication_lag = pcts(&s.lag);
    rep.max_backlog = s.max_backlog.iter().flatten().copied().max().unwrap_or(0);
    rep.fenced_writes = s.failovers.iter().map(|f| f.void_writes).sum();
    rep.failover_rpo_us = s.failovers.iter().map(|f| f.rpo_us).max().unwrap_or(0);
    rep.connect_failures = s.connect_failures;
    rep.shed = s.shed;
    rep.served = s.served;
    rep.lww_discards = s.lww_discards;
    rep.catch_up_us = s.catch_ups.first().map_or(0, |c| c.1);
    if let Some((r, st, e)) = outage {
        let ch = &g.router().changes;
        rep.detect_us = ch
            .iter()
            .find(|c| c.1 == r && !c.2 && c.0 >= st)
            .map_or(0, |c| c.0 - st);
        rep.failback_us = ch
            .iter()
            .find(|c| c.1 == r && c.2 && c.0 >= e)
            .map_or(0, |c| c.0 - e);
        rep.routing_rto_us = s.last_connect_failure_us.saturating_sub(st);
    }
    rep.cross_region_bytes = g.net().total_bytes();
    rep.converged = g.converged();
    rep.divergent_keys = g.divergent_keys() as u64;
    (rep, g)
}

/// The four configurations of the load test: three strategies sized N+1,
/// and CRDTs sized only for each region's own peak.
pub fn standard_configs() -> Vec<(&'static str, Config)> {
    let n_plus_1 = [1, 2, 2];
    let n = [1, 1, 1];
    let mk = |s: Strategy, workers: [usize; N]| Config {
        workers,
        ..Config::lesson(s)
    };
    vec![
        ("LWW, N+1 capacity", mk(Strategy::Lww, n_plus_1)),
        ("CRDT, N+1 capacity", mk(Strategy::Crdt, n_plus_1)),
        ("Home region, N+1 capacity", mk(Strategy::Home, n_plus_1)),
        ("CRDT, N capacity (no headroom)", mk(Strategy::Crdt, n)),
    ]
}

#[cfg(test)]
mod tests {
    use super::*;

    fn small() -> Workload {
        Workload {
            duration_us: 6_000_000,
            rate_per_s: 300.0,
            outage: Some((2, 2_000_000, 5_000_000)),
            move_back_after_us: 1_000_000,
            ..Workload::standard()
        }
    }

    #[test]
    fn a_short_run_converges_and_counts_everything() {
        let mut c = Config::lesson(Strategy::Crdt);
        c.workers = [1, 2, 2];
        let r = run("t", c, &small());
        assert!(r.converged, "divergent {}", r.divergent_keys);
        assert_eq!(r.lost_increments, 0);
        assert!(r.all.requests > 1_500);
        assert_eq!(r.all.requests, r.outcomes.values().sum::<u64>());
        assert_eq!(
            r.all.requests,
            r.before.requests + r.during.requests + r.after.requests
        );
        assert!(r.local.p50 < 20_000 && r.remote.p50 > r.local.p50);
        assert!(
            r.detect_us >= 2_000_000 && r.detect_us <= 3_000_000,
            "{r:#?}"
        );
        assert!(r.failback_us > 0 && r.catch_up_us > 0);
        assert_eq!(r.ryw_violations, r.ryw_violations_stranded);
        assert!(r.connect_failures > 0);
    }

    #[test]
    fn the_same_seed_gives_the_same_report() {
        let c = Config::lesson(Strategy::Lww);
        let w = Workload {
            outage: None,
            duration_us: 2_000_000,
            ..small()
        };
        assert_eq!(run("a", c.clone(), &w), run("a", c, &w));
    }
}
