//! A seeded random search over the cluster and the rebalancer: joins,
//! drains, crashes and network cuts at any step of any move, with clients
//! writing and reading through old routing tables all the while.
//!
//! After every run: no acknowledged write is lost, no read ever returned
//! something older than a write acknowledged before it, every partition has
//! its full number of healthy replicas with the same data, nothing of a move
//! is left behind, and no move ended on a node that was already lost. A node
//! only crashes or is cut off while every partition it holds has another
//! healthy replica: with two copies, losing both at once loses data by
//! design.
//!
//! Author: Animesh Kumar Dubey

use partitioning_rebalancing::cluster::{Cluster, ClusterConfig, NodeId, Op, Phase, Reply};
use partitioning_rebalancing::planner::{RebalanceConfig, Rebalancer, Strategy};
use partitioning_rebalancing::rng::SplitMix64;
use std::collections::BTreeMap;

const KEYS: u64 = 80;
type Table = Vec<(u64, Option<NodeId>)>;

struct Run {
    rng: SplitMix64,
    c: Cluster,
    rb: Rebalancer,
    now: u64,
    /// One client keeps a fresh table, the other learns only by `MOVED`.
    tables: [Table; 2],
    acked: BTreeMap<String, u64>,
    next_node: NodeId,
    crashes: u64,
}

fn table_of(c: &Cluster) -> Table {
    c.table()
        .routes
        .iter()
        .map(|r| (r.epoch, r.leader()))
        .collect()
}

impl Run {
    fn new(seed: u64) -> Run {
        let mut rng = SplitMix64::new(seed);
        let cfg = ClusterConfig {
            partitions: 12,
            replication: 2 + rng.below(2) as usize,
            ..ClusterConfig::default()
        };
        let c = Cluster::new(cfg, &[1, 2, 3, 4]).unwrap();
        let rb = Rebalancer::new(RebalanceConfig {
            strategy: if rng.chance(0.3) {
                Strategy::ModN
            } else {
                Strategy::MinimalMoves
            },
            ..RebalanceConfig::default()
        });
        let t = table_of(&c);
        Run {
            rng,
            c,
            rb,
            now: 0,
            tables: [t.clone(), t],
            acked: BTreeMap::new(),
            next_node: 5,
            crashes: 0,
        }
    }

    /// One request by client `who`, following up to three redirects.
    fn request(&mut self, who: usize, write: bool) {
        let key = format!("k{}", self.rng.below(KEYS));
        let p = self.c.partition_of(&key) as usize;
        let floor = self.acked.get(&key).copied().unwrap_or(0);
        for _ in 0..4 {
            let (epoch, Some(node)) = self.tables[who][p] else {
                return;
            };
            let op = if write {
                Op::Put {
                    value: "v".into(),
                    size: 10,
                }
            } else {
                Op::Get
            };
            match self.c.handle(node, &key, epoch, op) {
                Reply::Written { version } => {
                    assert!(version > floor);
                    self.acked.insert(key, version);
                    return;
                }
                Reply::Found(e) => {
                    let got = e.map_or(0, |e| e.version);
                    assert!(got >= floor, "stale read of {key}: {got} < {floor}");
                    return;
                }
                Reply::Moved { leader, epoch, .. } => self.tables[who][p] = (epoch, leader),
                Reply::TryAgain { .. } => return,
                Reply::Unavailable { .. } => {
                    self.tables[who] = table_of(&self.c);
                    return;
                }
            }
        }
    }

    /// Whether every partition on `n` has another replica that is healthy.
    fn can_lose(&self, n: NodeId) -> bool {
        let mut on_n = self.c.table().routes.iter();
        on_n.all(|r| {
            !r.replicas.contains(&n)
                || r.replicas.iter().any(|&o| {
                    let s = &self.c.nodes()[&o];
                    o != n && s.up && !s.isolated
                })
        })
    }

    fn any_node(&mut self) -> NodeId {
        // Mostly a node that takes part in a move, to hit moves half way.
        let m = self.c.active_migrations();
        if !m.is_empty() && self.rng.chance(0.7) {
            let m = &self.c.migrations()[&m[self.rng.below(m.len() as u64) as usize]];
            let leader = self.c.table().routes[m.partition as usize].leader();
            return if self.rng.chance(0.5) {
                m.to
            } else {
                leader.unwrap_or(m.to)
            };
        }
        1 + self.rng.below(u64::from(self.next_node) - 1) as NodeId
    }

    fn trouble(&mut self) {
        let n = self.any_node();
        let s = self.c.nodes()[&n].clone();
        let live = self.c.live_nodes().len();
        let rf = self.c.config().replication;
        match self.rng.below(5) {
            0 if s.up && self.can_lose(n) && live > rf => {
                self.c.kill(n);
                self.crashes += 1;
            }
            1 if s.up && !s.isolated && self.can_lose(n) => self.c.isolate(n),
            2 if s.isolated => {
                self.c.heal(n);
                self.rb.replan(&self.c, "node back");
            }
            3 if self.next_node < 9 => {
                self.c.add_node(self.next_node);
                self.next_node += 1;
                self.rb.replan(&self.c, "node added");
            }
            4 if !s.draining && live > rf => {
                self.c.drain(n);
                self.rb.replan(&self.c, "node removed");
            }
            _ => {}
        }
    }

    /// 10 ms of the background thread: detection, starts, steps and flips.
    fn background(&mut self) {
        self.now += 10;
        if !self.c.tick(self.now).is_empty() {
            self.rb.replan(&self.c, "node failed");
        }
        self.rb.start_ready(&mut self.c);
        for id in self.c.active_migrations() {
            if self.rng.chance(0.5) {
                if self.c.migrations()[&id].phase == Phase::Frozen {
                    let m = self.c.migrations()[&id].clone();
                    if self.c.flip(id).is_ok() {
                        // A flip never gives up a copy for a lost one.
                        let to = &self.c.nodes()[&m.to];
                        assert!(to.up && !to.isolated, "flip onto lost n{}", m.to);
                    }
                } else {
                    self.c.advance(id, 20);
                }
            }
        }
    }

    fn check(&self) {
        let rf = self.c.config().replication;
        let live = self.c.live_nodes();
        let nodes = self.c.nodes();
        for (p, r) in self.c.table().routes.iter().enumerate() {
            let p = p as u32;
            assert!(
                r.replicas.len() >= rf.min(live.len()) && r.replicas.len() <= rf,
                "p{p}: {:?} on {live:?}",
                r.replicas
            );
            let healthy = |n: &NodeId| nodes[n].up && !nodes[n].declared_dead;
            assert!(r.replicas.iter().all(healthy), "p{p}: {:?}", r.replicas);
            if live.len() >= rf {
                assert!(r.replicas.iter().all(|n| live.contains(n)), "p{p}: drained");
            }
            let first = &nodes[&r.replicas[0]].replicas[&p].data;
            for (n, s) in nodes.iter().filter(|(_, s)| s.up) {
                let Some(copy) = s.replicas.get(&p) else {
                    assert!(!r.replicas.contains(n), "p{p}: no copy on n{n}");
                    continue;
                };
                assert!(r.replicas.contains(n), "p{p}: copy left on n{n}");
                assert_eq!(&copy.data, first, "p{p}: replicas differ");
                assert!(!copy.frozen && copy.log.is_none(), "p{p}: still moving");
            }
        }
        for (k, v) in &self.acked {
            let got = self.c.read_authoritative(k).map_or(0, |e| e.version);
            assert!(got >= *v, "{k}: acknowledged write {v} lost, holds {got}");
        }
    }

    fn run(mut self) -> (u64, u64) {
        for _ in 0..1_200 {
            self.background();
            for _ in 0..3 {
                let who = self.rng.below(2) as usize;
                let write = self.rng.chance(0.6);
                self.request(who, write);
            }
            if self.rng.chance(0.05) {
                self.tables[0] = table_of(&self.c);
            }
            if self.rng.chance(0.02) {
                self.trouble();
            }
        }
        // No more trouble: the cluster must repair itself.
        for n in 1..self.next_node {
            if self.c.nodes()[&n].isolated {
                self.c.heal(n);
                self.rb.replan(&self.c, "node back");
            }
        }
        let detected = self.now + 4_000;
        let mut steps = 0;
        while self.now < detected || !self.rb.idle(&self.c) {
            self.background();
            steps += 1;
            assert!(steps < 20_000, "the rebalance never ends");
        }
        self.check();
        (self.crashes, self.c.stats.moves_aborted)
    }
}

/// Runs the seeds and returns the crashes and the aborted moves they hit.
pub fn search(seeds: std::ops::Range<u64>) -> (u64, u64) {
    let (mut crashes, mut aborted) = (0, 0);
    for seed in seeds {
        let r = std::panic::catch_unwind(|| Run::new(seed).run());
        let (c, a) = r.unwrap_or_else(|_| panic!("seed {seed} breaks an invariant"));
        crashes += c;
        aborted += a;
    }
    (crashes, aborted)
}

#[test]
fn random_crashes_cuts_drains_and_joins_lose_nothing() {
    let (crashes, aborted) = search(0..200);
    assert!(crashes > 50 && aborted > 50, "{crashes} {aborted}");
}
