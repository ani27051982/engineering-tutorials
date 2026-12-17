//! A fleet of ID nodes behind a router, in one or more datacenters.
//!
//! **How the ID space is partitioned.** An ID generator has no data to
//! shard, but it does partition something: the ID space itself. The bit
//! layout gives every `(datacenter, worker)` pair its own slice, and each
//! node owns one slice through a lease. Adding nodes adds slices; the
//! *per-node* ceiling is fixed by the sequence bits (2^bits per ms), so a
//! fleet scales out by adding nodes, never by making one node faster.
//!
//! **Multi-datacenter layout.** Each datacenter has its own lease store
//! for its own worker numbers and puts its number in the datacenter field.
//! No call ever crosses datacenters to make an ID, and two datacenters can
//! never collide because their datacenter fields differ. A client normally
//! asks its own datacenter; if every local node is down the router fails
//! over to another datacenter, and the IDs simply carry that datacenter's
//! number.
//!
//! **Routing and skew.** [`Policy::LeastLoaded`] sends each request to the
//! node with the least queued work (ties taken in turn). [`Policy::Sticky`] pins a client to a
//! node (a long-lived connection, session affinity): fine for many small
//! clients, but one hot client then exhausts one node's sequence while the
//! others idle. [`Policy::RoundRobin`] spreads evenly but ignores load.
//! A node that fails three times in a row is ejected for 10 ms (outlier
//! ejection, a small circuit breaker), so a node stuck behind a clock step
//! does not swallow every retry.
//!
//! **Order across nodes.** IDs are strictly increasing per node, but only
//! *roughly* sorted across the fleet: clock skew between nodes and the
//! sequence within a millisecond put a later ID below an earlier one.
//! [`ksort`] measures how far out of order a stream of IDs is.
//!
//! Every node runs the real [`IdNode`] on its own [`FakeClock`], so the
//! simulation in [`crate::loadsim`] and the tests drive the same code a
//! deployment would.
//!
//! Author: Animesh Kumar Dubey

use crate::clock::{Clock, FakeClock};
use crate::lease::{KeeperEvent, LeaseError, LeaseKeeper, LeaseStore};
use crate::node::{IdNode, Layout, LeaseWindow, NodeError, Rollback};
use std::sync::Arc;

/// How the router picks a node.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Policy {
    /// The local node with the least queued work.
    LeastLoaded,
    /// Local nodes in turn.
    RoundRobin,
    /// A client always goes to the same local node (hash of its key).
    Sticky,
}

/// Fleet settings.
#[derive(Debug, Clone, Copy)]
pub struct FleetConfig {
    /// Bit layout of every node.
    pub layout: Layout,
    /// The epoch in Unix ms.
    pub epoch_ms: u64,
    /// What a node does when its clock steps back.
    pub strategy: Rollback,
    /// Lease length in each datacenter's store.
    pub ttl_ms: u64,
    /// Routing policy.
    pub policy: Policy,
    /// Simulated cost of one request (parse, lock, respond), in us.
    pub request_cost_us: u64,
    /// Simulated cost of one ID, in us.
    pub id_cost_us: u64,
}

/// Failures in a row before a node is ejected.
pub const EJECT_AFTER: u32 = 3;
/// How long an ejected node is skipped, in us.
pub const EJECT_FOR_US: u64 = 10_000;

/// One node: the generator, its own clock, its lease keeper and its queue.
#[derive(Debug)]
pub struct FleetNode {
    /// Name, unique in the fleet.
    pub name: String,
    /// The generator.
    pub node: IdNode,
    /// The node's clock (true time + `skew_ms`).
    pub clock: Arc<FakeClock>,
    /// Keeps the lease on the worker number.
    pub keeper: LeaseKeeper,
    /// How far this node's clock is from true time, in ms (a jump changes it).
    pub skew_ms: i64,
    /// True time (us) when the node's queue is empty again.
    pub busy_until_us: u64,
    /// Requests served (successfully).
    pub served: u64,
    fails_in_a_row: u32,
    ejected_until_us: u64,
}

/// What [`FleetNode::serve`] did.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Served {
    /// The IDs, each with the true time (us) it was made.
    pub ids: Vec<(u64, u64)>,
    /// True time (us) the request finished.
    pub finish_us: u64,
    /// Why it stopped early, if it did.
    pub error: Option<NodeError>,
}

impl FleetNode {
    fn local_ms(&self, true_us: u64) -> u64 {
        ((true_us / 1_000) as i64 + self.skew_ms).max(0) as u64
    }

    fn true_us_of(&self, local_ms: u64) -> u64 {
        ((local_ms as i64 - self.skew_ms).max(0) as u64) * 1_000
    }

    /// Whether the router may send work here at `now_us`: it holds a lease
    /// that has not run out by its own clock, and it is not ejected.
    pub fn healthy(&self, now_us: u64) -> bool {
        let lease_ok = match self.node.lease() {
            LeaseWindow::Held { expires_ms, .. } => self.local_ms(now_us) < expires_ms,
            LeaseWindow::Static => true,
            LeaseWindow::Lost => false,
        };
        lease_ok && now_us >= self.ejected_until_us
    }

    /// Serve one request for `count` IDs arriving at true time `arrival_us`:
    /// wait for the queue, set the node's clock, call the real generator,
    /// and charge the time it took (including any sleep on the clock).
    pub fn serve(&mut self, arrival_us: u64, count: u64, cfg: &FleetConfig) -> Served {
        let start = arrival_us.max(self.busy_until_us);
        self.clock.set(self.local_ms(start));
        let mut ids = Vec::with_capacity(count as usize);
        let mut error = None;
        let mut t = start + cfg.request_cost_us;
        for _ in 0..count {
            match self.node.next_id() {
                Ok(id) => {
                    // A sleep on the clock (sequence exhausted, waiting out
                    // a step) moves this node's time forward.
                    t = t.max(self.true_us_of(self.clock.now_ms())) + cfg.id_cost_us;
                    ids.push((t, id));
                }
                Err(e) => {
                    error = Some(e);
                    break;
                }
            }
        }
        let finish_us = t.max(self.true_us_of(self.clock.now_ms()));
        self.busy_until_us = finish_us;
        if error.is_some() {
            self.fails_in_a_row += 1;
            if self.fails_in_a_row >= EJECT_AFTER {
                self.ejected_until_us = finish_us + EJECT_FOR_US;
                self.fails_in_a_row = 0;
            }
        } else {
            self.fails_in_a_row = 0;
            self.served += 1;
        }
        Served {
            ids,
            finish_us,
            error,
        }
    }
}

/// One datacenter: its lease store and its nodes.
#[derive(Debug)]
pub struct Datacenter {
    /// The datacenter number (the ID field).
    pub id: u64,
    /// Lease store for this datacenter's worker numbers.
    pub store: LeaseStore,
    /// The nodes.
    pub nodes: Vec<FleetNode>,
}

/// A fleet of ID nodes in one or more datacenters, behind one router.
#[derive(Debug)]
pub struct Fleet {
    cfg: FleetConfig,
    /// The datacenters.
    pub dcs: Vec<Datacenter>,
    rr: Vec<usize>, // one turn counter per datacenter
    named: u64,
}

impl Fleet {
    /// A fleet with `nodes_per_dc[i]` nodes in datacenter `i`, every node
    /// leasing its worker number at true time `now_ms` (Unix ms).
    pub fn new(cfg: FleetConfig, nodes_per_dc: &[usize], now_ms: u64) -> Result<Fleet, LeaseError> {
        let mut f = Fleet {
            cfg,
            dcs: Vec::new(),
            rr: vec![0; nodes_per_dc.len()],
            named: 0,
        };
        for (i, &n) in nodes_per_dc.iter().enumerate() {
            f.dcs.push(Datacenter {
                id: i as u64,
                store: LeaseStore::new(cfg.layout.max_worker() + 1, cfg.ttl_ms),
                nodes: Vec::new(),
            });
            for _ in 0..n {
                f.add_node(i, now_ms)?;
            }
        }
        Ok(f)
    }

    /// The configuration.
    pub fn config(&self) -> &FleetConfig {
        &self.cfg
    }

    /// Every node, in datacenter order.
    pub fn nodes(&self) -> impl Iterator<Item = &FleetNode> {
        self.dcs.iter().flat_map(|d| d.nodes.iter())
    }

    /// Number of nodes.
    pub fn len(&self) -> usize {
        self.nodes().count()
    }

    /// Whether the fleet has no nodes.
    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }

    /// The node at a flat index (datacenter order).
    pub fn node_mut(&mut self, flat: usize) -> &mut FleetNode {
        self.dcs
            .iter_mut()
            .flat_map(|d| d.nodes.iter_mut())
            .nth(flat)
            .expect("node index")
    }

    /// Scale out: start a node in datacenter `dc`; it leases the lowest
    /// free worker number. Returns its index in the datacenter.
    pub fn add_node(&mut self, dc: usize, now_ms: u64) -> Result<usize, LeaseError> {
        self.named += 1;
        let name = format!("dc{dc}-n{}", self.named);
        let mut keeper = LeaseKeeper::new(&name, self.named);
        let d = &mut self.dcs[dc];
        let lease = match keeper.tick(&mut d.store, now_ms) {
            KeeperEvent::Acquired(l) => l,
            _ => {
                return Err(if d.store.is_reachable() {
                    LeaseError::NoFreeWorker
                } else {
                    LeaseError::Unavailable
                })
            }
        };
        let clock = Arc::new(FakeClock::new(now_ms));
        let mut node = IdNode::new(
            clock.clone(),
            self.cfg.epoch_ms,
            self.cfg.layout,
            d.id,
            lease.worker,
            self.cfg.strategy,
        )
        .expect("worker numbers come from the store's range");
        node.assign(lease.worker, lease.valid_from_ms, lease.expires_ms)
            .expect("in range");
        d.nodes.push(FleetNode {
            name,
            node,
            clock,
            keeper,
            skew_ms: 0,
            busy_until_us: now_ms * 1_000,
            served: 0,
            fails_in_a_row: 0,
            ejected_until_us: 0,
        });
        Ok(d.nodes.len() - 1)
    }

    /// Scale in: stop node `idx` of datacenter `dc` cleanly, releasing its
    /// lease so the number can be reused at once.
    pub fn remove_node(&mut self, dc: usize, idx: usize) -> FleetNode {
        let d = &mut self.dcs[dc];
        let mut n = d.nodes.remove(idx);
        let below = n.node.issued_below_ms().unwrap_or(0);
        // A failed release is safe: the lease simply expires.
        let _ = n.keeper.release(&mut d.store, below);
        n
    }

    /// Run every keeper at true time `now_ms` and apply what it got to its
    /// node: new expiries, a fenced lease, a new worker number.
    pub fn tick_leases(&mut self, now_ms: u64) {
        for d in &mut self.dcs {
            for n in &mut d.nodes {
                match n.keeper.tick(&mut d.store, now_ms) {
                    KeeperEvent::Acquired(l) | KeeperEvent::Renewed(l) => {
                        n.node
                            .assign(l.worker, l.valid_from_ms, l.expires_ms)
                            .expect("in range");
                    }
                    KeeperEvent::Fenced => n.node.lose_lease(),
                    KeeperEvent::Idle | KeeperEvent::RetryAt(_) => {}
                }
            }
        }
    }

    /// Pick a node for a client of datacenter `client_dc` with key `key`
    /// at true time `now_us`, skipping `exclude` (flat indexes). Local
    /// nodes first; other datacenters only when no local node is healthy.
    pub fn route(
        &mut self,
        client_dc: usize,
        key: u64,
        now_us: u64,
        exclude: &[usize],
    ) -> Option<usize> {
        let mut offset = 0;
        let mut per_dc = Vec::new();
        for (i, d) in self.dcs.iter().enumerate() {
            let healthy: Vec<usize> = (0..d.nodes.len())
                .filter(|&j| d.nodes[j].healthy(now_us) && !exclude.contains(&(offset + j)))
                .map(|j| offset + j)
                .collect();
            per_dc.push((i, healthy));
            offset += d.nodes.len();
        }
        let home = client_dc.min(per_dc.len().saturating_sub(1));
        let order = std::iter::once(home).chain((0..per_dc.len()).filter(|&i| i != home));
        for dc in order {
            let cands = &per_dc[dc].1;
            if cands.is_empty() {
                continue;
            }
            let pick = match self.cfg.policy {
                Policy::LeastLoaded => {
                    // Least queued work; ties (usually several idle nodes)
                    // are broken in turn, so idle nodes share the traffic
                    // instead of the first one taking all of it.
                    let load = |f: usize| self.flat(f).busy_until_us.max(now_us);
                    let best = cands.iter().map(|&f| load(f)).min().expect("non-empty");
                    let tied: Vec<usize> =
                        cands.iter().copied().filter(|&f| load(f) == best).collect();
                    self.rr[dc] = self.rr[dc].wrapping_add(1);
                    tied[self.rr[dc] % tied.len()]
                }
                Policy::RoundRobin => {
                    self.rr[dc] = self.rr[dc].wrapping_add(1);
                    cands[self.rr[dc] % cands.len()]
                }
                Policy::Sticky => cands[(mix(key) % cands.len() as u64) as usize],
            };
            return Some(pick);
        }
        None
    }

    fn flat(&self, f: usize) -> &FleetNode {
        self.nodes().nth(f).expect("node index")
    }
}

fn mix(mut z: u64) -> u64 {
    z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
    z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
    z ^ (z >> 31)
}

/// How far out of order a stream of IDs is (IDs in the order they were
/// made, across all nodes).
#[derive(Debug, Clone, Default, PartialEq)]
pub struct KSort {
    /// IDs measured.
    pub ids: u64,
    /// IDs whose millisecond is earlier than that of an ID made before
    /// them (out of order by a whole millisecond or more; inside one
    /// millisecond IDs sort by datacenter and worker, not by time, which
    /// `max_displacement` counts).
    pub late_ids: u64,
    /// The stream is k-sorted for this k: no ID is more than k places from
    /// where it would be in sorted order.
    pub max_displacement: u64,
    /// Largest gap, in ms of the timestamp field, between an ID and the
    /// newest timestamp seen before it.
    pub max_lag_ms: u64,
}

impl KSort {
    /// `late_ids / ids` (0 for an empty stream).
    pub fn late_fraction(&self) -> f64 {
        if self.ids == 0 {
            0.0
        } else {
            self.late_ids as f64 / self.ids as f64
        }
    }
}

/// Measure the k-sortedness of `ids` (in the order they were made).
pub fn ksort(ids: &[u64], layout: &Layout) -> KSort {
    let mut sorted: Vec<(u64, usize)> = ids.iter().copied().zip(0..).collect();
    sorted.sort_unstable();
    let max_displacement = sorted
        .iter()
        .enumerate()
        .map(|(rank, &(_, pos))| rank.abs_diff(pos) as u64)
        .max()
        .unwrap_or(0);
    let (mut max_ts, mut late, mut lag) = (0u64, 0u64, 0u64);
    for &id in ids {
        let ts = layout.decompose(id).timestamp_ms;
        if ts < max_ts {
            late += 1;
            lag = lag.max(max_ts - ts);
        }
        max_ts = max_ts.max(ts);
    }
    KSort {
        ids: ids.len() as u64,
        late_ids: late,
        max_displacement,
        max_lag_ms: lag,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::snowflake::TUTORIAL_EPOCH_MS;
    use std::collections::HashSet;

    const NOW: u64 = TUTORIAL_EPOCH_MS + 1_000;

    fn cfg(policy: Policy) -> FleetConfig {
        FleetConfig {
            layout: Layout::WIDE_FLEET,
            epoch_ms: TUTORIAL_EPOCH_MS,
            strategy: Rollback::Wait { max_ms: 10 },
            ttl_ms: 10_000,
            policy,
            request_cost_us: 20,
            id_cost_us: 1,
        }
    }

    #[test]
    fn nodes_lease_distinct_workers_per_datacenter() {
        let f = Fleet::new(cfg(Policy::LeastLoaded), &[3, 2], NOW).unwrap();
        let pairs: Vec<(u64, u64)> = f
            .nodes()
            .map(|n| (n.node.datacenter(), n.node.worker()))
            .collect();
        assert_eq!(pairs, vec![(0, 0), (0, 1), (0, 2), (1, 0), (1, 1)]);
        assert_eq!((f.len(), f.is_empty()), (5, false));
        assert_eq!(f.config().layout, Layout::WIDE_FLEET);
    }

    #[test]
    fn serve_charges_sequence_waits_to_the_queue() {
        let c = cfg(Policy::LeastLoaded);
        let mut f = Fleet::new(c, &[1], NOW).unwrap();
        let n = f.node_mut(0);
        let t0 = NOW * 1_000;
        // 600 IDs at 256 per ms: two waits for the next millisecond.
        let s = n.serve(t0, 600, &c);
        assert!(s.error.is_none());
        assert_eq!(n.node.stats().exhaustion_waits, 2);
        assert!(s.finish_us >= t0 + 2_000, "{}", s.finish_us - t0);
        assert!(s
            .ids
            .windows(2)
            .all(|w| w[0].0 <= w[1].0 && w[0].1 < w[1].1));
        // A request that arrives meanwhile queues behind it.
        let s2 = n.serve(t0 + 10, 1, &c);
        assert!(s2.finish_us > s.finish_us);
    }

    #[test]
    fn least_loaded_spreads_a_hot_client_and_sticky_does_not() {
        for (policy, want_waits) in [(Policy::LeastLoaded, false), (Policy::Sticky, true)] {
            let c = cfg(policy);
            let mut f = Fleet::new(c, &[4], NOW).unwrap();
            let t0 = NOW * 1_000;
            // One hot client: 60 requests of 10 IDs in one millisecond
            // (600 IDs; one node makes only 256 per ms).
            for i in 0..60 {
                let at = t0 + i * 10;
                let k = f.route(0, 42, at, &[]).unwrap();
                f.node_mut(k).serve(at, 10, &c);
            }
            let waits: u64 = f.nodes().map(|n| n.node.stats().exhaustion_waits).sum();
            let busiest = f.nodes().map(|n| n.served).max().unwrap();
            if want_waits {
                assert_eq!(busiest, 60, "sticky: one node takes the whole hot client");
                assert_eq!(waits, 2);
            } else {
                assert!(busiest <= 25, "least loaded: {busiest}");
                assert_eq!(waits, 0);
            }
        }
    }

    #[test]
    fn round_robin_takes_turns_and_failover_crosses_datacenters() {
        let mut f = Fleet::new(cfg(Policy::RoundRobin), &[2, 1], NOW).unwrap();
        let t = NOW * 1_000;
        let picks: Vec<usize> = (0..4).map(|_| f.route(0, 0, t, &[]).unwrap()).collect();
        assert_eq!(picks, vec![1, 0, 1, 0]);
        // Both local nodes excluded: datacenter 1 answers.
        assert_eq!(f.route(0, 0, t, &[0, 1]), Some(2));
        assert_eq!(f.route(0, 0, t, &[0, 1, 2]), None);
        // A client of a datacenter that does not exist uses the last one.
        assert_eq!(f.route(9, 0, t, &[]), Some(2));
    }

    #[test]
    fn a_failing_node_is_ejected_then_tried_again() {
        let c = FleetConfig {
            strategy: Rollback::Refuse,
            ..cfg(Policy::LeastLoaded)
        };
        let mut f = Fleet::new(c, &[2], NOW).unwrap();
        let t0 = NOW * 1_000;
        f.node_mut(0).serve(t0, 1, &c);
        f.node_mut(0).skew_ms = -50; // NTP stepped node 0 back 50 ms
        for i in 0..EJECT_AFTER as u64 {
            assert!(f.node_mut(0).serve(t0 + 100 + i, 1, &c).error.is_some());
        }
        assert!(!f.node_mut(0).healthy(t0 + 200));
        assert_eq!(f.route(0, 0, t0 + 200, &[]), Some(1));
        assert!(f.node_mut(0).healthy(t0 + 200 + EJECT_FOR_US));
    }

    #[test]
    fn scaling_in_and_out_reuses_workers_without_duplicates() {
        let c = cfg(Policy::RoundRobin);
        let mut f = Fleet::new(c, &[4], NOW).unwrap();
        let mut seen = HashSet::new();
        let mut t = NOW * 1_000;
        let mut take = |f: &mut Fleet, t: &mut u64| {
            for _ in 0..200 {
                let k = f.route(0, 0, *t, &[]).unwrap();
                for (_, id) in f.node_mut(k).serve(*t, 5, &c).ids {
                    assert!(seen.insert(id), "duplicate {id}");
                }
                *t += 50;
            }
        };
        take(&mut f, &mut t);
        // Scale in to 2: the leases of workers 1 and 2 are released ...
        let gone = f.remove_node(0, 1);
        f.remove_node(0, 1);
        assert_eq!(gone.node.worker(), 1);
        take(&mut f, &mut t);
        // ... and scale out to 4 again: the new nodes reuse 1 and 2, starting
        // after the last timestamps their old holders issued.
        let now_ms = t / 1_000;
        let a = f.add_node(0, now_ms).unwrap();
        f.add_node(0, now_ms).unwrap();
        assert_eq!(f.dcs[0].nodes[a].node.worker(), 1);
        take(&mut f, &mut t);
        assert_eq!(seen.len(), 3 * 200 * 5);
    }

    #[test]
    fn leases_are_renewed_and_a_fenced_node_stops() {
        let c = FleetConfig {
            ttl_ms: 900,
            ..cfg(Policy::LeastLoaded)
        };
        let mut f = Fleet::new(c, &[1], NOW).unwrap();
        f.tick_leases(NOW + 300);
        let LeaseWindow::Held { expires_ms, .. } = f.dcs[0].nodes[0].node.lease() else {
            panic!()
        };
        assert_eq!(expires_ms, NOW + 1_200);
        // The store is unreachable past the expiry: the node stops issuing.
        f.dcs[0].store.set_reachable(false);
        for ms in (NOW + 301)..(NOW + 1_300) {
            f.tick_leases(ms);
        }
        let n = f.node_mut(0);
        let s = n.serve((NOW + 1_250) * 1_000, 1, &c);
        assert!(matches!(s.error, Some(NodeError::LeaseExpired { .. })));
        assert!(!n.healthy((NOW + 1_250) * 1_000));
        // Back: the next renewal (after the jittered backoff) is fenced,
        // because the lease expired meanwhile; then a new lease is taken.
        f.dcs[0].store.set_reachable(true);
        let mut ms = NOW + 1_300;
        while f.dcs[0].nodes[0].keeper.stats().fenced == 0 {
            f.tick_leases(ms);
            ms += 1;
        }
        assert_eq!(f.dcs[0].nodes[0].node.lease(), LeaseWindow::Lost);
        assert!(f.dcs[0].nodes[0].keeper.stats().failures >= 2);
        f.tick_leases(ms);
        assert!(f.node_mut(0).serve(ms * 1_000, 1, &c).error.is_none());
        let mut full = Fleet::new(
            FleetConfig {
                layout: Layout::new(41, 5, 1, 16).unwrap(),
                ..c
            },
            &[2],
            NOW,
        )
        .unwrap();
        assert_eq!(full.add_node(0, NOW), Err(LeaseError::NoFreeWorker));
        full.dcs[0].store.set_reachable(false);
        assert_eq!(full.add_node(0, NOW), Err(LeaseError::Unavailable));
    }

    #[test]
    fn ksort_measures_disorder() {
        let l = Layout::WIDE_FLEET;
        let id = |ts, w, s| {
            l.compose(&crate::snowflake::SnowflakeParts {
                timestamp_ms: ts,
                datacenter: 0,
                worker: w,
                sequence: s,
            })
        };
        let sorted = [id(1, 0, 0), id(1, 0, 1), id(2, 0, 0)];
        assert_eq!(
            ksort(&sorted, &l),
            KSort {
                ids: 3,
                late_ids: 0,
                max_displacement: 0,
                max_lag_ms: 0
            }
        );
        // Same millisecond, worker 1 first: out of place, but not late.
        let same_ms = [id(1, 1, 0), id(1, 0, 0)];
        assert_eq!(
            ksort(&same_ms, &l),
            KSort {
                ids: 2,
                late_ids: 0,
                max_displacement: 1,
                max_lag_ms: 0
            }
        );
        // Node 1's clock is 3 ms behind: its ID made last sorts first.
        let skewed = [id(5, 0, 0), id(6, 0, 0), id(3, 1, 0)];
        let k = ksort(&skewed, &l);
        assert_eq!((k.late_ids, k.max_displacement, k.max_lag_ms), (1, 2, 3));
        assert!((k.late_fraction() - 1.0 / 3.0).abs() < 1e-9);
        assert_eq!(ksort(&[], &l).late_fraction(), 0.0);
    }
}
