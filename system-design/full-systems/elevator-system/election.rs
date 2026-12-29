//! Controller failover: a primary and a standby group controller, a lease
//! in a small coordination store, and fencing tokens.
//!
//! Only one controller may dispatch at a time. Each building runs two
//! controller processes, A (`ctl-a`, primary) and B (`ctl-b`, standby). Whoever holds the
//! lease in the [`LeaseStore`] dispatches; it renews every `renew_s` and
//! the lease runs out `ttl_s` after the last renewal. Every grant of a new
//! lease comes with a bigger fencing token, and every command to a car
//! carries the sender's token. A car remembers the biggest token it has
//! seen and refuses anything older ([`crate::car::Car::accept_token`]).
//! A new leader announces its token to every car before it does anything
//! else.
//!
//! What the controllers know lives in the field, not in the controller:
//! the hall buttons stay lit until answered and every car knows its own
//! stops, so a new leader rebuilds its picture by reading them. Nothing
//! is lost in a takeover; calls only wait a little longer.
//!
//! [`run_failover`] plays three failures against the same traffic:
//!
//! * **crash**: A dies; B takes over once the lease runs out.
//! * **pause**: A freezes (think a long garbage collection pause or a
//!   stalled virtual machine) right after it checked its lease and before
//!   it sent its commands. B takes over. When A wakes it does not know
//!   time passed and sends the round of commands it had prepared, for
//!   calls B already gave to other cars. Without fencing two cars come
//!   for one call (split brain); with fencing every stale command is
//!   refused.
//! * **blip**: A cannot reach the store for a while but is otherwise fine.
//!   A short lease turns that into a needless failover.
//!
//! Author: Animesh Kumar Dubey

use crate::car::{Dir, Floor};
use crate::dispatch::{Call, Dispatcher, Etd, GroupView};
use crate::sim::{Sim, SimConfig};
use crate::study::population;
use crate::traffic::{pattern_trips, Pattern};
use std::collections::BTreeSet;

/// The coordination store holding the controller lease (one key, with a
/// compare and set on the holder and a time to live). In production this
/// is a consensus-backed store; here it is a struct on the virtual clock.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct LeaseStore {
    holder: Option<&'static str>,
    token: u64,
    expires_at: f64,
}

impl LeaseStore {
    /// Take the lease if it is free or has run out. Returns the new
    /// fencing token.
    pub fn acquire(&mut self, node: &'static str, now: f64, ttl_s: f64) -> Option<u64> {
        if self.holder.is_some() && now < self.expires_at {
            return None;
        }
        self.token += 1;
        self.holder = Some(node);
        self.expires_at = now + ttl_s;
        Some(self.token)
    }

    /// Extend the lease, only if `node` still holds it with `token` and
    /// it has not run out.
    pub fn renew(&mut self, node: &'static str, token: u64, now: f64, ttl_s: f64) -> bool {
        if self.holder == Some(node) && self.token == token && now < self.expires_at {
            self.expires_at = now + ttl_s;
            true
        } else {
            false
        }
    }

    /// Current holder and token, if the lease has not run out.
    pub fn holder(&self, now: f64) -> Option<(&'static str, u64)> {
        self.holder
            .filter(|_| now < self.expires_at)
            .map(|h| (h, self.token))
    }
}

/// The two controllers of a running building, for the HTTP service:
/// each renews or tries to take the lease on its own timer.
#[derive(Debug, Clone)]
pub struct ControllerPair {
    /// The lease.
    pub store: LeaseStore,
    nodes: [PairNode; 2],
    ttl_s: f64,
    renew_s: f64,
    /// Leases granted after the first one.
    pub failovers: u64,
}

#[derive(Debug, Clone)]
struct PairNode {
    name: &'static str,
    token: Option<u64>,
    next_renew: f64,
    up: bool,
}

/// One controller as the status endpoint shows it.
#[derive(Debug, Clone, PartialEq)]
pub struct NodeStatus {
    /// `ctl-a` or `ctl-b`.
    pub name: &'static str,
    /// Process running.
    pub up: bool,
    /// Token it believes it holds.
    pub token: Option<u64>,
}

impl ControllerPair {
    /// Both up; `ctl-a` takes the lease on its first timer.
    pub fn new(ttl_s: f64, renew_s: f64) -> ControllerPair {
        let node = |name, next_renew| PairNode {
            name,
            token: None,
            next_renew,
            up: true,
        };
        ControllerPair {
            store: LeaseStore::default(),
            nodes: [node("ctl-a", 0.0), node("ctl-b", renew_s / 2.0)],
            ttl_s,
            renew_s,
            failovers: 0,
        }
    }

    /// Run the controllers' lease timers at `now`. Returns a new grant
    /// (name, token), which the caller announces to the cars.
    pub fn tick(&mut self, now: f64) -> Option<(&'static str, u64)> {
        let mut granted = None;
        for n in self.nodes.iter_mut().filter(|n| n.up) {
            if now + 1e-9 < n.next_renew {
                continue;
            }
            n.next_renew = now + self.renew_s;
            match n.token {
                Some(t) if self.store.renew(n.name, t, now, self.ttl_s) => {}
                Some(_) => n.token = None,
                None => {
                    if let Some(t) = self.store.acquire(n.name, now, self.ttl_s) {
                        n.token = Some(t);
                        if t > 1 {
                            self.failovers += 1;
                        }
                        granted = Some((n.name, t));
                    }
                }
            }
        }
        granted
    }

    /// The controller dispatching now: the lease holder, if its process is
    /// up and knows that it holds this lease. A process that crashed and came
    /// back lost its token; it waits for the old lease to run out like any
    /// standby, although the store still shows its name.
    pub fn acting(&self, now: f64) -> Option<(&'static str, u64)> {
        let (name, t) = self.store.holder(now)?;
        self.nodes
            .iter()
            .any(|n| n.name == name && n.up && n.token == Some(t))
            .then_some((name, t))
    }

    /// Kill or restart a controller process. Returns false for an
    /// unknown name.
    pub fn set_up(&mut self, name: &str, up: bool, now: f64) -> bool {
        let Some(n) = self.nodes.iter_mut().find(|n| n.name == name) else {
            return false;
        };
        if !up {
            n.token = None; // its memory dies with it
        } else if !n.up {
            n.next_renew = now; // a fresh process starts as a standby
        }
        n.up = up;
        true
    }

    /// Both controllers.
    pub fn status(&self) -> Vec<NodeStatus> {
        self.nodes
            .iter()
            .map(|n| NodeStatus {
                name: n.name,
                up: n.up,
                token: n.token,
            })
            .collect()
    }
}

/// What goes wrong with controller A.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Failure {
    /// Nothing.
    None,
    /// A dies at `at_s`.
    Crash {
        /// When, s.
        at_s: f64,
    },
    /// A freezes at `at_s` for `for_s` seconds, mid-round.
    Pause {
        /// When, s.
        at_s: f64,
        /// How long, s.
        for_s: f64,
    },
    /// A cannot reach the store from `at_s` for `for_s` seconds.
    Blip {
        /// When, s.
        at_s: f64,
        /// How long, s.
        for_s: f64,
    },
}

/// One failover experiment.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct FailoverConfig {
    /// Lease time to live, s.
    pub ttl_s: f64,
    /// Renewal period, s.
    pub renew_s: f64,
    /// Cars check fencing tokens.
    pub fencing: bool,
    /// What happens to A.
    pub failure: Failure,
    /// Minutes of lunchtime traffic.
    pub minutes: u32,
    /// Traffic seed.
    pub seed: u64,
}

impl FailoverConfig {
    /// 3 s lease renewed every second, fencing on, ten minutes of
    /// lunchtime traffic.
    pub fn new(failure: Failure) -> FailoverConfig {
        FailoverConfig {
            ttl_s: 3.0,
            renew_s: 1.0,
            fencing: true,
            failure,
            minutes: 10,
            seed: 7,
        }
    }
}

/// What happened.
#[derive(Debug, Clone, PartialEq)]
pub struct FailoverReport {
    /// Every lease grant: (time s, node, token).
    pub grants: Vec<(f64, &'static str, u64)>,
    /// Seconds during which no controller dispatched.
    pub leaderless_s: f64,
    /// Commands A sent after it had lost the lease.
    pub stale_sent: u64,
    /// Of those, refused by the cars' fencing check.
    pub stale_refused: u64,
    /// Of those, accepted by a car.
    pub stale_accepted: u64,
    /// Hall calls that ended up with two cars coming.
    pub double_assigned: u64,
    /// Stops where nobody got in or out.
    pub wasted_stops: u64,
    /// Passengers.
    pub passengers: u64,
    /// Delivered exactly once.
    pub delivered: u64,
    /// Delivered twice (must be 0).
    pub duplicate_deliveries: u64,
    /// Longest wait, s.
    pub wait_max_s: f64,
    /// Safety invariant violations.
    pub violations: u64,
}

struct Node {
    name: &'static str,
    token: Option<u64>,
    next_renew: f64,
}

/// Run one failover experiment.
pub fn run_failover(fc: FailoverConfig) -> FailoverReport {
    let cfg = SimConfig {
        fencing: fc.fencing,
        ..SimConfig::default()
    };
    let span = fc.minutes as f64 * 60.0;
    let trips = pattern_trips(Pattern::Lunch, population(&cfg), cfg.floors, span, fc.seed);
    let mut sim = Sim::new(cfg, Box::new(Etd::default()), trips);
    let mut store = LeaseStore::default();
    let mut nodes = [
        Node {
            name: "ctl-a",
            token: None,
            next_renew: 0.0,
        },
        Node {
            name: "ctl-b",
            token: None,
            next_renew: 0.5,
        },
    ];
    let mut grants = Vec::new();
    // A's own memory of which calls it has assigned, and the round it had
    // prepared when it froze.
    let mut a_table: BTreeSet<(Floor, Dir)> = BTreeSet::new();
    let mut a_frozen_round: Option<Vec<crate::dispatch::CarView>> = None;
    let mut a_dispatcher = Etd::default();
    let (mut stale_sent, mut stale_refused) = (0u64, 0u64);
    let mut leaderless_ticks = 0u64;
    let dt = sim.cfg.dt;
    let end = span + 1800.0;
    while sim.now() < end && (sim.now() < span || sim.in_flight() > 0) {
        let now = sim.now();
        let a_dead = matches!(fc.failure, Failure::Crash { at_s } if now >= at_s);
        let a_frozen = matches!(fc.failure, Failure::Pause { at_s, for_s } if now >= at_s && now < at_s + for_s);
        let a_cut_off = matches!(fc.failure, Failure::Blip { at_s, for_s } if now >= at_s && now < at_s + for_s);
        // A wakes up and finishes the round it was in: it assigns every
        // call it has not assigned itself, with its old token, using the
        // picture of the cars it had before it froze.
        if a_frozen_round.is_some() && !a_frozen {
            // Its picture of the cars is the one it had when it froze.
            let views = a_frozen_round.take().unwrap_or_default();
            if let Some(tok) = nodes[0].token {
                let timing = sim.cfg.timing();
                let view = GroupView {
                    now,
                    cars: &views,
                    floors: sim.cfg.floors,
                    timing,
                };
                for (f, d, _) in sim.hall_calls_on() {
                    if a_table.contains(&(f, d)) {
                        continue;
                    }
                    let call = Call {
                        floor: f,
                        dir: d,
                        dest: None,
                        age_s: 0.0,
                        bank: 0,
                    };
                    if let Some(car) = a_dispatcher.assign(&call, &view) {
                        stale_sent += 1;
                        if !sim.stale_assign(tok, car, f, d) {
                            stale_refused += 1;
                        }
                        a_table.insert((f, d));
                    }
                }
            }
        }
        if matches!(fc.failure, Failure::Pause { at_s, .. } if (now - at_s).abs() < dt / 2.0) {
            a_frozen_round = Some(sim.views());
        }
        // Lease work, on each node's timer.
        for (i, n) in nodes.iter_mut().enumerate() {
            let runs = if i == 0 { !a_dead && !a_frozen } else { true };
            if !runs || now + 1e-9 < n.next_renew {
                continue;
            }
            n.next_renew = now + fc.renew_s;
            if i == 0 && a_cut_off {
                continue; // cannot reach the store
            }
            match n.token {
                Some(t) => {
                    if !store.renew(n.name, t, now, fc.ttl_s) {
                        n.token = None; // stepped down
                    }
                }
                None => {
                    if let Some(t) = store.acquire(n.name, now, fc.ttl_s) {
                        n.token = Some(t);
                        grants.push((crate::rng::round_to(now, 1), n.name, t));
                        sim.announce_token(t);
                    }
                }
            }
        }
        // A deposed leader that has not noticed yet keeps its token in
        // memory; dispatch is done by whoever the store says holds it.
        let holder = store.holder(now);
        let acting = holder.filter(|(name, _)| match *name {
            "ctl-a" => !a_dead && !a_frozen,
            _ => true,
        });
        sim.leader_token = acting.map(|(_, t)| t);
        if acting.is_none() {
            leaderless_ticks += 1;
        }
        if acting.is_some_and(|(name, _)| name == "ctl-a") {
            a_table = sim
                .hall_calls_on()
                .into_iter()
                .map(|(f, d, _)| (f, d))
                .collect();
        }
        sim.step();
    }
    let r = sim.report();
    FailoverReport {
        grants,
        leaderless_s: crate::rng::round_to(leaderless_ticks as f64 * dt, 1),
        stale_sent,
        stale_refused,
        stale_accepted: sim.stats.stale_accepted,
        double_assigned: sim.stats.double_assigned,
        wasted_stops: sim.stats.wasted_stops,
        passengers: r.passengers,
        delivered: r.delivered,
        duplicate_deliveries: sim.stats.duplicate_deliveries,
        wait_max_s: r.wait_max_s,
        violations: r.violations,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_store_grants_one_holder_and_bigger_tokens() {
        let mut s = LeaseStore::default();
        assert_eq!(s.acquire("A", 0.0, 3.0), Some(1));
        assert_eq!(s.acquire("B", 1.0, 3.0), None);
        assert!(s.renew("A", 1, 2.0, 3.0));
        assert_eq!(s.acquire("B", 4.9, 3.0), None);
        assert_eq!(s.acquire("B", 5.0, 3.0), Some(2));
        assert!(!s.renew("A", 1, 5.1, 3.0), "a deposed holder cannot renew");
        assert_eq!(s.holder(6.0), Some(("B", 2)));
        assert_eq!(s.holder(8.0), None);
    }

    #[test]
    fn the_pair_fails_over_and_the_old_primary_rejoins_as_standby() {
        let mut p = ControllerPair::new(3.0, 1.0);
        assert_eq!(p.tick(0.0), Some(("ctl-a", 1)));
        for k in 1..=100 {
            assert_eq!(p.tick(k as f64 * 0.1), None, "renewals keep the lease");
        }
        assert_eq!(p.acting(10.0), Some(("ctl-a", 1)));
        assert!(p.set_up("ctl-a", false, 10.0));
        let mut t = 10.0;
        let mut grant = None;
        while grant.is_none() {
            t += 0.1;
            grant = p.tick(t);
        }
        assert_eq!(grant.unwrap(), ("ctl-b", 2));
        assert!(t > 11.0 && t < 13.6, "{t}");
        assert!(p.set_up("ctl-a", true, t));
        for k in 1..50 {
            assert_eq!(p.tick(t + k as f64 * 0.1), None);
        }
        assert_eq!(p.acting(t + 5.0), Some(("ctl-b", 2)));
        assert_eq!(p.failovers, 1);
        assert!(!p.set_up("nope", false, 0.0));
    }

    #[test]
    fn a_leader_restarted_within_its_lease_has_lost_its_token() {
        let mut p = ControllerPair::new(3.0, 1.0);
        assert_eq!(p.tick(0.0), Some(("ctl-a", 1)));
        assert!(p.set_up("ctl-a", false, 0.5));
        assert!(p.set_up("ctl-a", true, 1.0));
        assert_eq!(p.acting(1.0), None, "the store still names ctl-a");
        let mut t = 1.0;
        let grant = loop {
            t += 0.1;
            assert!(t < 5.0);
            match p.tick(t) {
                Some(g) => break g,
                None => assert_eq!(p.acting(t), None),
            }
        };
        assert_eq!(grant.1, 2, "a new lease, a new token");
        assert_eq!(p.acting(t), Some(grant));
    }

    #[test]
    fn a_crash_hands_over_within_the_lease_and_loses_nothing() {
        let r = run_failover(FailoverConfig::new(Failure::Crash { at_s: 200.0 }));
        assert_eq!(r.grants.len(), 2);
        assert_eq!(r.grants[1].1, "ctl-b");
        assert!(
            r.grants[1].0 > 200.0 && r.grants[1].0 <= 200.0 + 3.0 + 1.0 + 0.1,
            "{:?}",
            r.grants
        );
        assert!(r.leaderless_s <= 4.1, "{}", r.leaderless_s);
        assert_eq!(r.delivered, r.passengers);
        assert_eq!(r.duplicate_deliveries, 0);
        assert_eq!(r.violations, 0);
    }

    #[test]
    fn a_paused_primary_is_fenced_off() {
        let pause = Failure::Pause {
            at_s: 200.0,
            for_s: 30.0,
        };
        let fenced = run_failover(FailoverConfig::new(pause));
        assert!(fenced.stale_sent > 0, "the woken primary must try to act");
        assert_eq!(fenced.stale_refused, fenced.stale_sent);
        assert_eq!(fenced.double_assigned, 0);
        let open = run_failover(FailoverConfig {
            fencing: false,
            ..FailoverConfig::new(pause)
        });
        assert_eq!(open.stale_refused, 0);
        assert!(open.double_assigned > 0, "split brain without fencing");
        for r in [&fenced, &open] {
            assert_eq!(r.delivered, r.passengers);
            assert_eq!(r.violations, 0);
        }
    }

    #[test]
    fn a_short_lease_turns_a_network_blip_into_a_failover() {
        let blip = Failure::Blip {
            at_s: 200.25,
            for_s: 1.5,
        };
        let short = run_failover(FailoverConfig {
            ttl_s: 1.2,
            ..FailoverConfig::new(blip)
        });
        let normal = run_failover(FailoverConfig::new(blip));
        assert_eq!(normal.grants.len(), 1, "{:?}", normal.grants);
        assert!(short.grants.len() >= 2, "{:?}", short.grants);
    }
}
