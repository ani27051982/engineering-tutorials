//! The simulated network between replicas: latency by region pair, jitter,
//! dropped messages, slow links, partitions, crashed nodes, and the failure
//! detector's (delayed) view of all of that.
//!
//! Nothing here sleeps: [`Network::send`] returns the virtual time at which
//! a message would arrive, or `None` if it is lost. The cluster puts the
//! delivery on its event queue.
//!
//! * Latency: one-way `base + exp(jitter)`, with a much larger base between
//!   regions (35 ms one way here, so a cross-region round trip is about
//!   74 ms: the "L" of PACELC).
//! * A **partition** assigns every node to a group; messages between groups
//!   are dropped. Healing removes the groups. A **crash** makes a node
//!   unreachable from everyone (it keeps its data, like a restart).
//! * The **failure detector** is modelled as the true reachability, seen
//!   `detect_ms` late (a phi-accrual detector with its threshold set to
//!   about one second behaves roughly like that). So for the first second of
//!   a partition coordinators still send to replicas they cannot reach and
//!   time out; afterwards they fail fast. After healing they keep failing
//!   fast for another second.
//!
//! Author: Animesh Kumar Dubey

use crate::rng::SplitMix64;
use crate::version::NodeId;
use std::collections::BTreeMap;

/// Latency, loss and detection settings.
#[derive(Debug, Clone, PartialEq)]
pub struct NetConfig {
    /// One-way latency inside a region, microseconds.
    pub intra_us: u64,
    /// Mean of the exponential jitter added inside a region.
    pub intra_jitter_us: f64,
    /// One-way latency between regions.
    pub cross_us: u64,
    /// Mean of the exponential jitter added between regions.
    pub cross_jitter_us: f64,
    /// Probability that any message between two nodes is lost.
    pub drop_prob: f64,
    /// How late the failure detector sees a change of reachability.
    pub detect_ms: u64,
}

impl Default for NetConfig {
    fn default() -> Self {
        NetConfig {
            intra_us: 250,
            intra_jitter_us: 150.0,
            cross_us: 35_000,
            cross_jitter_us: 2_000.0,
            drop_prob: 0.0,
            detect_ms: 1_000,
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
struct Reach {
    groups: Option<Vec<u32>>,
    crashed: Vec<bool>,
}

impl Reach {
    fn ok(&self, a: NodeId, b: NodeId) -> bool {
        if a == b {
            return !self.crashed[a];
        }
        if self.crashed[a] || self.crashed[b] {
            return false;
        }
        match &self.groups {
            Some(g) => g[a] == g[b],
            None => true,
        }
    }
}

/// The network: which nodes can talk, and how long a message takes.
#[derive(Debug, Clone)]
pub struct Network {
    /// Settings.
    pub cfg: NetConfig,
    region_of: Vec<usize>,
    now: Reach,
    /// Every change of reachability, oldest first (for the detector's view).
    history: Vec<(u64, Reach)>,
    link_delay_us: BTreeMap<(NodeId, NodeId), u64>,
    /// Messages handed to [`Network::send`].
    pub sent: u64,
    /// Messages lost to a partition or a crash.
    pub cut: u64,
    /// Messages lost at random (`drop_prob`).
    pub dropped: u64,
}

impl Network {
    /// A fully connected network of nodes in the given regions.
    pub fn new(cfg: NetConfig, region_of: Vec<usize>) -> Self {
        let n = region_of.len();
        let reach = Reach {
            groups: None,
            crashed: vec![false; n],
        };
        Network {
            cfg,
            region_of,
            history: vec![(0, reach.clone())],
            now: reach,
            link_delay_us: BTreeMap::new(),
            sent: 0,
            cut: 0,
            dropped: 0,
        }
    }

    /// Add a node. It is treated as having always been up (so the failure
    /// detector does not need a second to see it), in group 0 if a
    /// partition is active.
    pub fn add_node(&mut self, region: usize) {
        self.region_of.push(region);
        for r in self
            .history
            .iter_mut()
            .map(|(_, r)| r)
            .chain(std::iter::once(&mut self.now))
        {
            r.crashed.push(false);
            if let Some(g) = &mut r.groups {
                g.push(0);
            }
        }
    }

    fn set(&mut self, at: u64, r: Reach) {
        self.now = r.clone();
        self.history.push((at, r));
    }

    /// Split the nodes into groups (`group[i]` for node `i`); only nodes in
    /// the same group can talk.
    pub fn partition(&mut self, at: u64, group: Vec<u32>) {
        assert_eq!(group.len(), self.region_of.len(), "one group per node");
        let mut r = self.now.clone();
        r.groups = Some(group);
        self.set(at, r);
    }

    /// Remove the partition.
    pub fn heal(&mut self, at: u64) {
        let mut r = self.now.clone();
        r.groups = None;
        self.set(at, r);
    }

    /// Crash (`true`) or restart (`false`) a node. Its data survives.
    pub fn set_crashed(&mut self, at: u64, node: NodeId, crashed: bool) {
        let mut r = self.now.clone();
        r.crashed[node] = crashed;
        self.set(at, r);
    }

    /// Is a partition active?
    pub fn partitioned(&self) -> bool {
        self.now.groups.is_some()
    }

    /// Is the node crashed?
    pub fn crashed(&self, node: NodeId) -> bool {
        self.now.crashed[node]
    }

    /// Add `us` of one-way delay to every message from `from` to `to` (a slow
    /// or congested link); 0 removes it.
    pub fn set_link_delay(&mut self, from: NodeId, to: NodeId, us: u64) {
        if us == 0 {
            self.link_delay_us.remove(&(from, to));
        } else {
            self.link_delay_us.insert((from, to), us);
        }
    }

    /// Can `a` and `b` talk right now?
    pub fn reachable(&self, a: NodeId, b: NodeId) -> bool {
        self.now.ok(a, b)
    }

    fn reach_at(&self, t: u64) -> &Reach {
        let i = self.history.partition_point(|(at, _)| *at <= t);
        &self.history[i.saturating_sub(1)].1
    }

    /// Could `a` and `b` talk at virtual time `t`?
    pub fn reachable_at(&self, a: NodeId, b: NodeId, t: u64) -> bool {
        self.reach_at(t).ok(a, b)
    }

    /// The failure detector on `observer`: does it believe `target` is up at
    /// `now`? It sees reachability `detect_ms` late.
    pub fn believes_up(&self, observer: NodeId, target: NodeId, now: u64) -> bool {
        observer == target
            || self.reachable_at(
                observer,
                target,
                now.saturating_sub(self.cfg.detect_ms * 1000),
            )
    }

    /// Since when has `observer` believed `target` down (None if it believes
    /// it up)? Used for the hint window.
    pub fn believed_down_since(&self, observer: NodeId, target: NodeId, now: u64) -> Option<u64> {
        if self.believes_up(observer, target, now) {
            return None;
        }
        let lag = self.cfg.detect_ms * 1000;
        let seen = now.saturating_sub(lag);
        // The start of the unreachable stretch that contains `seen`.
        let mut since: Option<u64> = None;
        for (at, r) in &self.history {
            if *at > seen {
                break;
            }
            if r.ok(observer, target) {
                since = None;
            } else if since.is_none() {
                since = Some(*at);
            }
        }
        let since = since.unwrap_or(0);
        Some(since + lag)
    }

    /// The region of a node.
    pub fn region(&self, node: NodeId) -> usize {
        self.region_of[node]
    }

    /// One-way latency for a message from `a` to `b` (no loss), microseconds.
    pub fn latency(&self, a: NodeId, b: NodeId, rng: &mut SplitMix64) -> u64 {
        if a == b {
            return 0;
        }
        let (base, jitter) = if self.region_of[a] == self.region_of[b] {
            (self.cfg.intra_us, self.cfg.intra_jitter_us)
        } else {
            (self.cfg.cross_us, self.cfg.cross_jitter_us)
        };
        base + rng.exp(jitter) as u64 + self.link_delay_us.get(&(a, b)).copied().unwrap_or(0)
    }

    /// Send a message at `now`: the arrival time, or `None` if it is lost.
    /// A node always reaches itself at once.
    pub fn send(
        &mut self,
        from: NodeId,
        to: NodeId,
        now: u64,
        rng: &mut SplitMix64,
    ) -> Option<u64> {
        if from == to {
            return if self.now.crashed[from] {
                None
            } else {
                Some(now)
            };
        }
        self.sent += 1;
        if !self.reachable(from, to) {
            self.cut += 1;
            return None;
        }
        // Always draw, so the random sequence does not depend on drop_prob.
        let lost = rng.chance(self.cfg.drop_prob);
        let lat = self.latency(from, to, rng);
        if lost && self.cfg.drop_prob > 0.0 {
            self.dropped += 1;
            return None;
        }
        Some(now + lat)
    }

    /// A client's hop to or from its coordinator: intra-region latency, or
    /// cross-region latency when the client talks to the other region.
    pub fn client_hop(&self, same_region: bool, rng: &mut SplitMix64) -> u64 {
        if same_region {
            self.cfg.intra_us + rng.exp(self.cfg.intra_jitter_us) as u64
        } else {
            self.cfg.cross_us + rng.exp(self.cfg.cross_jitter_us) as u64
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn net() -> Network {
        Network::new(NetConfig::default(), vec![0, 0, 0, 1, 1])
    }

    #[test]
    fn latency_depends_on_the_region_pair() {
        let mut n = net();
        let mut rng = SplitMix64::new(1);
        let intra = n.send(0, 1, 0, &mut rng).unwrap();
        let cross = n.send(0, 3, 0, &mut rng).unwrap();
        assert!((250..5_000).contains(&intra), "{intra}");
        assert!((35_000..60_000).contains(&cross), "{cross}");
        assert_eq!(n.send(2, 2, 7, &mut rng), Some(7));
        n.set_link_delay(0, 1, 400_000);
        assert!(n.send(0, 1, 0, &mut rng).unwrap() > 400_000);
        assert!(
            n.send(1, 0, 0, &mut rng).unwrap() < 400_000,
            "one direction only"
        );
    }

    #[test]
    fn partitions_cut_messages_and_the_detector_sees_them_late() {
        let mut n = net();
        let mut rng = SplitMix64::new(2);
        n.partition(10_000_000, vec![0, 0, 0, 1, 1]);
        assert!(n.send(0, 3, 10_000_000, &mut rng).is_none());
        assert!(n.send(3, 4, 10_000_000, &mut rng).is_some());
        assert_eq!(n.cut, 1);
        // Seen down only after detect_ms (1 s).
        assert!(n.believes_up(0, 3, 10_500_000));
        assert!(!n.believes_up(0, 3, 11_000_000));
        assert_eq!(n.believed_down_since(0, 3, 12_000_000), Some(11_000_000));
        n.heal(20_000_000);
        assert!(n.reachable(0, 3));
        assert!(!n.believes_up(0, 3, 20_500_000), "still seen down for 1 s");
        assert!(n.believes_up(0, 3, 21_000_000));
        // A crash cuts a node from everyone; restarting brings it back.
        n.set_crashed(30_000_000, 1, true);
        assert!(!n.reachable(0, 1) && !n.reachable(1, 1) && n.crashed(1));
        n.set_crashed(31_000_000, 1, false);
        assert!(n.reachable(0, 1));
    }

    #[test]
    fn random_drops_are_counted() {
        let mut n = net();
        n.cfg.drop_prob = 0.5;
        let mut rng = SplitMix64::new(3);
        let delivered = (0..1_000)
            .filter(|_| n.send(0, 1, 0, &mut rng).is_some())
            .count();
        assert!((400..600).contains(&delivered), "{delivered}");
        assert_eq!(n.dropped as usize + delivered, 1_000);
    }
}
