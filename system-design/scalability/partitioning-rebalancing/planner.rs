//! The placement driver's rebalancer: what to move ([`plan_moves`],
//! [`plan_leaders`], [`HotSpotPolicy`]), how fast ([`Pacer`]) and how many
//! at once ([`Rebalancer`]).
//!
//! **Triggers.** A node added (move replicas onto it), a node removed or
//! declared dead (re-create the replicas it held, from the survivors), and
//! a hot spot (one node serving much more than the mean: move leadership
//! or a partition off it). The service reacts to the first two; the hot-spot
//! policy needs the load of every partition, which the service does not
//! count, so only the worked examples run it.
//!
//! **Two strategies** with the same machinery, to compare:
//!
//! * [`Strategy::MinimalMoves`]: first bring every partition back to its
//!   replication factor, then move one replica at a time from the node with
//!   the most to the node with the fewest until they differ by at most one.
//!   Adding a 5th node to 4 moves about 1/5 of the replicas, all onto it.
//! * [`Strategy::ModN`]: partition `p`'s replicas belong on
//!   `live[(p + i) mod n]`. Simple and stateless, and it moves most
//!   replicas every time `n` changes (the `hash mod N` problem, one level
//!   up).
//!
//! **Throttling.** Every chunk copied costs disk and network on the source
//! and the target, the same resources live requests need. [`Pacer`] caps
//! the bytes per second per node; `max_moves_per_node` caps the moves a node
//! takes part in at once.
//!
//! Author: Animesh Kumar Dubey

use crate::cluster::{node_name, Advance, Cluster, NodeId, PartitionId, RoutingTable};
use std::collections::{BTreeMap, BTreeSet, VecDeque};

/// One step a plan asks for.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Action {
    /// Copy a replica to `to`, replacing the one on `from` (or adding one).
    Move {
        /// The partition.
        partition: PartitionId,
        /// Replica replaced (`None`: add a replica).
        from: Option<NodeId>,
        /// New replica.
        to: NodeId,
        /// Trigger.
        reason: String,
    },
    /// Make follower `to` the leader (no data copied).
    TransferLeader {
        /// The partition.
        partition: PartitionId,
        /// New leader.
        to: NodeId,
        /// Trigger.
        reason: String,
    },
}

impl Action {
    /// One line for logs and worked examples.
    pub fn describe(&self) -> String {
        match self {
            Action::Move {
                partition,
                from: Some(f),
                to,
                reason,
            } => format!(
                "move p{partition} {} -> {} ({reason})",
                node_name(*f),
                node_name(*to)
            ),
            Action::Move {
                partition,
                from: None,
                to,
                reason,
            } => format!(
                "add a replica of p{partition} on {} ({reason})",
                node_name(*to)
            ),
            Action::TransferLeader {
                partition,
                to,
                reason,
            } => format!("leader of p{partition} -> {} ({reason})", node_name(*to)),
        }
    }
}

/// How a plan places replicas.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Strategy {
    /// Move as few replicas as balance needs.
    MinimalMoves,
    /// Replicas of `p` on `live[(p + i) mod n]` (moves most of them).
    ModN,
}

fn counts(routes: &[Vec<NodeId>], live: &[NodeId], leaders: bool) -> BTreeMap<NodeId, usize> {
    let mut c: BTreeMap<NodeId, usize> = live.iter().map(|&n| (n, 0)).collect();
    for r in routes {
        let it: Vec<NodeId> = if leaders {
            r.first().copied().into_iter().collect()
        } else {
            r.clone()
        };
        for n in it {
            if let Some(v) = c.get_mut(&n) {
                *v += 1;
            }
        }
    }
    c
}

/// The moves that take `table` to a balanced placement over `live` with
/// `rf` replicas per partition. With fewer live nodes than `rf` every live
/// node gets a replica and a draining node keeps its own: a drain never
/// lowers the number of copies. A partition whose every replica is lost has
/// nothing to copy from and is left out.
pub fn plan_moves(
    table: &RoutingTable,
    live: &[NodeId],
    rf: usize,
    strategy: Strategy,
    reason: &str,
) -> Vec<Action> {
    let mut routes: Vec<Vec<NodeId>> = table
        .routes
        .iter()
        .map(|r| {
            r.replicas
                .iter()
                .copied()
                .filter(|n| live.contains(n))
                .collect()
        })
        .collect();
    // Replicas on nodes that still serve but take no new replicas (draining):
    // each is replaced by a move rather than left behind.
    let mut leaving: Vec<Vec<NodeId>> = table
        .routes
        .iter()
        .map(|r| {
            r.replicas
                .iter()
                .copied()
                .filter(|n| !live.contains(n))
                .collect()
        })
        .collect();
    let full = rf;
    let rf = rf.min(live.len());
    let mut out = Vec::new();
    if live.is_empty() {
        return out;
    }
    match strategy {
        Strategy::ModN => {
            for (p, cur) in routes.iter().enumerate() {
                if cur.is_empty() && leaving[p].is_empty() {
                    continue;
                }
                let want: Vec<NodeId> = (0..rf).map(|i| live[(p + i) % live.len()]).collect();
                let mut copies = cur.len() + leaving[p].len();
                let mut remove = leaving[p].clone();
                remove.extend(cur.iter().copied().filter(|n| !want.contains(n)));
                for &to in want.iter().filter(|n| !cur.contains(n)) {
                    // Add missing copies first, then replace the others.
                    let from = if copies < full || remove.is_empty() {
                        copies += 1;
                        None
                    } else {
                        Some(remove.remove(0))
                    };
                    out.push(Action::Move {
                        partition: p as PartitionId,
                        from,
                        to,
                        reason: reason.to_string(),
                    });
                }
            }
        }
        Strategy::MinimalMoves => {
            // 1. Back to the replication factor.
            for p in 0..routes.len() {
                if routes[p].is_empty() && leaving[p].is_empty() {
                    continue;
                }
                while routes[p].len() < rf {
                    let c = counts(&routes, live, false);
                    let to = *live
                        .iter()
                        .filter(|n| !routes[p].contains(n))
                        .min_by_key(|&&n| (c[&n], n))
                        .expect("a node without this partition");
                    // Add missing copies first, then replace the others.
                    let from = if routes[p].len() + leaving[p].len() < full {
                        None
                    } else {
                        leaving[p].pop()
                    };
                    routes[p].push(to);
                    out.push(Action::Move {
                        partition: p as PartitionId,
                        from,
                        to,
                        reason: reason.to_string(),
                    });
                }
            }
            // 2. Spread replicas until counts differ by at most one.
            loop {
                let c = counts(&routes, live, false);
                let max = *live
                    .iter()
                    .max_by_key(|&&n| (c[&n], std::cmp::Reverse(n)))
                    .unwrap();
                let min = *live.iter().min_by_key(|&&n| (c[&n], n)).unwrap();
                if c[&max] <= c[&min] + 1 {
                    break;
                }
                // The highest partition id the donor holds and the receiver
                // does not (leader or follower: either may move).
                let pick = (0..routes.len())
                    .rev()
                    .find(|&p| routes[p].contains(&max) && !routes[p].contains(&min));
                let Some(p) = pick else { break };
                let pos = routes[p].iter().position(|&n| n == max).unwrap();
                routes[p][pos] = min;
                // A replica this plan only just puts on `max` goes straight
                // to `min`: one copy instead of two.
                let planned = out.iter_mut().find_map(|a| match a {
                    Action::Move { partition, to, .. }
                        if *partition == p as PartitionId && *to == max =>
                    {
                        Some(to)
                    }
                    _ => None,
                });
                if let Some(to) = planned {
                    *to = min;
                    continue;
                }
                out.push(Action::Move {
                    partition: p as PartitionId,
                    from: Some(max),
                    to: min,
                    reason: reason.to_string(),
                });
            }
        }
    }
    out
}

/// Leadership transfers that spread leaders evenly (minimal strategy) or
/// put each partition's leader on `live[p mod n]` (mod-N strategy). Only
/// existing followers can become leaders.
pub fn plan_leaders(
    table: &RoutingTable,
    live: &[NodeId],
    strategy: Strategy,
    reason: &str,
) -> Vec<Action> {
    let mut routes: Vec<Vec<NodeId>> = table.routes.iter().map(|r| r.replicas.clone()).collect();
    let mut out = Vec::new();
    if live.is_empty() {
        return out;
    }
    match strategy {
        Strategy::ModN => {
            for (p, r) in routes.iter().enumerate() {
                let want = live[p % live.len()];
                if r.first() != Some(&want) && r.contains(&want) {
                    out.push(Action::TransferLeader {
                        partition: p as PartitionId,
                        to: want,
                        reason: reason.to_string(),
                    });
                }
            }
        }
        Strategy::MinimalMoves => loop {
            let c = counts(&routes, live, true);
            let max = *live
                .iter()
                .max_by_key(|&&n| (c[&n], std::cmp::Reverse(n)))
                .unwrap();
            let pick = (0..routes.len())
                .filter(|&p| routes[p].first() == Some(&max))
                .flat_map(|p| routes[p][1..].iter().map(move |&f| (p, f)))
                .filter(|(_, f)| c.get(f).is_some_and(|&cf| cf + 1 < c[&max]))
                .min_by_key(|&(p, f)| (c[&f], f, p));
            let Some((p, f)) = pick else { break };
            let pos = routes[p].iter().position(|&n| n == f).unwrap();
            routes[p].swap(0, pos);
            out.push(Action::TransferLeader {
                partition: p as PartitionId,
                to: f,
                reason: reason.to_string(),
            });
        },
    }
    out
}

/// Load-based rebalancing with hysteresis: act only when the hottest node
/// serves more than `threshold` times the mean, only if the action lowers
/// the hottest node's load by at least `min_gain` (a fraction), and never
/// touch a partition again within `cooldown_windows`. Without the last two
/// rules a partition can bounce between two nodes every window.
#[derive(Debug, Clone)]
pub struct HotSpotPolicy {
    /// Act above `threshold x mean` node load.
    pub threshold: f64,
    /// Required drop of the hottest node's load, as a fraction.
    pub min_gain: f64,
    /// Windows a moved partition is left alone.
    pub cooldown_windows: u64,
    window: u64,
    last_moved: BTreeMap<PartitionId, u64>,
}

/// What one window of the hot-spot policy decided.
#[derive(Debug, Clone, PartialEq)]
pub struct HotSpotDecision {
    /// The action, if any.
    pub action: Option<Action>,
    /// Hottest node's load over the mean, before.
    pub max_over_mean: f64,
    /// Why nothing was done, if nothing was.
    pub note: String,
}

impl HotSpotPolicy {
    /// A policy.
    pub fn new(threshold: f64, min_gain: f64, cooldown_windows: u64) -> Self {
        HotSpotPolicy {
            threshold,
            min_gain,
            cooldown_windows,
            window: 0,
            last_moved: BTreeMap::new(),
        }
    }

    /// Node load = the requests of the partitions it leads (`loads[p]`).
    pub fn node_loads(
        table: &RoutingTable,
        live: &[NodeId],
        loads: &[u64],
    ) -> BTreeMap<NodeId, u64> {
        let mut l: BTreeMap<NodeId, u64> = live.iter().map(|&n| (n, 0)).collect();
        for (p, r) in table.routes.iter().enumerate() {
            if let Some(v) = r.leader().and_then(|n| l.get_mut(&n)) {
                *v += loads[p];
            }
        }
        l
    }

    /// Decide for one window of per-partition request counts.
    pub fn decide(
        &mut self,
        table: &RoutingTable,
        live: &[NodeId],
        loads: &[u64],
    ) -> HotSpotDecision {
        self.window += 1;
        let nl = Self::node_loads(table, live, loads);
        let total: u64 = nl.values().sum();
        let mean = total as f64 / live.len().max(1) as f64;
        let (&hot, &h) = nl
            .iter()
            .max_by_key(|(&n, &l)| (l, std::cmp::Reverse(n)))
            .unwrap();
        let ratio = if mean > 0.0 { h as f64 / mean } else { 0.0 };
        let mut d = HotSpotDecision {
            action: None,
            max_over_mean: ratio,
            note: String::new(),
        };
        if ratio <= self.threshold {
            d.note = "below threshold".into();
            return d;
        }
        let goal = h as f64 * (1.0 - self.min_gain);
        let mut cands: Vec<PartitionId> = (0..table.routes.len() as PartitionId)
            .filter(|&p| table.routes[p as usize].leader() == Some(hot))
            .collect();
        cands.sort_by_key(|&p| (std::cmp::Reverse(loads[p as usize]), p));
        for p in cands {
            if self
                .last_moved
                .get(&p)
                .is_some_and(|&w| self.window - w <= self.cooldown_windows)
            {
                continue;
            }
            let l = loads[p as usize];
            let route = &table.routes[p as usize];
            // Cheapest first: hand leadership to a follower on a cooler node.
            let follower = route.replicas[1..]
                .iter()
                .filter(|f| nl.contains_key(f))
                .min_by_key(|&&f| (nl[&f], f));
            if let Some(&f) = follower {
                if ((h - l).max(nl[&f] + l) as f64) < goal {
                    self.last_moved.insert(p, self.window);
                    d.action = Some(Action::TransferLeader {
                        partition: p,
                        to: f,
                        reason: "hot spot".into(),
                    });
                    return d;
                }
            }
            let cool = live
                .iter()
                .filter(|n| !route.replicas.contains(n))
                .min_by_key(|&&n| (nl[&n], n));
            if let Some(&c) = cool {
                if ((h - l).max(nl[&c] + l) as f64) < goal {
                    self.last_moved.insert(p, self.window);
                    d.action = Some(Action::Move {
                        partition: p,
                        from: Some(hot),
                        to: c,
                        reason: "hot spot".into(),
                    });
                    return d;
                }
            }
        }
        d.note = format!(
            "no move lowers {} by {:.0}%: one partition carries the load (split the hot key)",
            node_name(hot),
            self.min_gain * 100.0
        );
        d
    }
}

/// Paces copy traffic: each node may spend at most `bytes_per_s` on
/// migrations (as source or target). `None` means unthrottled.
#[derive(Debug, Clone, Default)]
pub struct Pacer {
    /// The cap per node.
    pub bytes_per_s: Option<u64>,
    free_at_us: BTreeMap<NodeId, u64>,
}

impl Pacer {
    /// A pacer.
    pub fn new(bytes_per_s: Option<u64>) -> Self {
        Pacer {
            bytes_per_s,
            free_at_us: BTreeMap::new(),
        }
    }

    /// Earliest time (microseconds) a chunk of `bytes` touching `nodes` may
    /// start; books the nodes' budget from then on.
    pub fn reserve(&mut self, nodes: &[NodeId], bytes: u64, now_us: u64) -> u64 {
        let Some(rate) = self.bytes_per_s else {
            return now_us;
        };
        let start = nodes
            .iter()
            .map(|n| self.free_at_us.get(n).copied().unwrap_or(0))
            .max()
            .unwrap_or(0)
            .max(now_us);
        let cost = bytes.saturating_mul(1_000_000) / rate.max(1);
        for &n in nodes {
            self.free_at_us.insert(n, start.saturating_add(cost));
        }
        start
    }

    /// When a node's budget is free again.
    pub fn free_at(&self, n: NodeId) -> u64 {
        self.free_at_us.get(&n).copied().unwrap_or(0)
    }
}

/// Settings for [`Rebalancer`].
#[derive(Debug, Clone)]
pub struct RebalanceConfig {
    /// Placement strategy.
    pub strategy: Strategy,
    /// Moves a node takes part in at once (as source leader or target).
    pub max_moves_per_node: usize,
    /// Bytes per copy step.
    pub chunk_bytes: u64,
    /// Per-node copy bandwidth cap (`None`: unthrottled).
    pub bytes_per_s: Option<u64>,
}

impl Default for RebalanceConfig {
    fn default() -> Self {
        RebalanceConfig {
            strategy: Strategy::MinimalMoves,
            max_moves_per_node: 2,
            chunk_bytes: 1 << 20,
            bytes_per_s: Some(32 << 20),
        }
    }
}

/// Runs a plan: starts moves within the per-node limit, and when every move
/// is done, balances leaders.
#[derive(Debug, Clone)]
pub struct Rebalancer {
    /// Settings.
    pub cfg: RebalanceConfig,
    /// Moves not started yet.
    pub pending: VecDeque<Action>,
    /// Pacer for copy traffic.
    pub pacer: Pacer,
    leaders_planned: bool,
    reason: String,
    /// Planned actions that could not start (the plan went stale).
    pub skipped: u64,
}

impl Rebalancer {
    /// A rebalancer with nothing to do.
    pub fn new(cfg: RebalanceConfig) -> Self {
        Rebalancer {
            pacer: Pacer::new(cfg.bytes_per_s),
            cfg,
            pending: VecDeque::new(),
            leaders_planned: true,
            reason: String::new(),
            skipped: 0,
        }
    }

    /// Plan again from the cluster's current table (after any trigger).
    /// Moves already running keep running.
    pub fn replan(&mut self, c: &Cluster, reason: &str) -> usize {
        let moving: Vec<PartitionId> = c
            .active_migrations()
            .iter()
            .map(|id| c.migrations()[id].partition)
            .collect();
        // Plan against the table as it will be once running moves flip.
        let mut t = c.table().clone();
        for id in c.active_migrations() {
            let m = &c.migrations()[&id];
            let r = &mut t.routes[m.partition as usize].replicas;
            match m.from.and_then(|f| r.iter().position(|&n| n == f)) {
                Some(pos) => r[pos] = m.to,
                None => r.push(m.to),
            }
        }
        self.pending = self.plan(c, &t, reason);
        // A partition already moving gets its next move after the current one.
        self.pending.make_contiguous().sort_by_key(
            |a| matches!(a, Action::Move { partition, .. } if moving.contains(partition)),
        );
        self.leaders_planned = false;
        self.reason = reason.to_string();
        self.pending.len()
    }

    fn plan(&self, c: &Cluster, t: &RoutingTable, reason: &str) -> VecDeque<Action> {
        plan_moves(
            t,
            &c.live_nodes(),
            c.config().replication,
            self.cfg.strategy,
            reason,
        )
        .into()
    }

    fn busy(c: &Cluster) -> BTreeMap<NodeId, usize> {
        let mut b = BTreeMap::new();
        for id in c.active_migrations() {
            let m = &c.migrations()[&id];
            *b.entry(m.to).or_insert(0) += 1;
            if let Some(l) = c.table().routes[m.partition as usize].leader() {
                *b.entry(l).or_insert(0) += 1;
            }
        }
        b
    }

    /// Start every pending move whose nodes have room and can be reached.
    /// When nothing is pending or running, plan once more: a move that was
    /// aborted or went stale since the last plan is made up for here. When
    /// that plan is empty too, apply leadership transfers. Returns the
    /// migrations started and the transfers applied.
    pub fn start_ready(&mut self, c: &mut Cluster) -> (Vec<u64>, Vec<Action>) {
        let mut started = self.start_pending(c);
        let quiet = |me: &Self, c: &Cluster| {
            me.pending.is_empty() && c.active_migrations().is_empty() && !me.leaders_planned
        };
        if !quiet(self, c) {
            return (started, Vec::new());
        }
        self.pending = self.plan(c, c.table(), &self.reason);
        started.extend(self.start_pending(c));
        if !quiet(self, c) {
            return (started, Vec::new());
        }
        self.leaders_planned = true;
        let mut transfers = Vec::new();
        for a in plan_leaders(c.table(), &c.live_nodes(), self.cfg.strategy, &self.reason) {
            if let Action::TransferLeader { partition, to, .. } = &a {
                if c.transfer_leader(*partition, *to).is_ok() {
                    transfers.push(a);
                }
            }
        }
        (started, transfers)
    }

    fn start_pending(&mut self, c: &mut Cluster) -> Vec<u64> {
        let mut started = Vec::new();
        let mut keep = VecDeque::new();
        // Partitions with an earlier move still waiting: a later one of the
        // same partition builds on it, so it must not overtake.
        let mut behind: BTreeSet<PartitionId> = BTreeSet::new();
        while let Some(a) = self.pending.pop_front() {
            let Action::Move {
                partition,
                from,
                to,
                reason,
            } = &a
            else {
                continue;
            };
            let busy = Self::busy(c);
            let leader = c.table().routes[*partition as usize].leader();
            let moving = c
                .active_migrations()
                .iter()
                .any(|id| c.migrations()[id].partition == *partition);
            let full = |n: Option<NodeId>| {
                n.is_some_and(|n| busy.get(&n).copied().unwrap_or(0) >= self.cfg.max_moves_per_node)
            };
            if moving
                || behind.contains(partition)
                || c.must_wait(*partition, *to)
                || full(Some(*to))
                || full(leader)
            {
                behind.insert(*partition);
                keep.push_back(a);
                continue;
            }
            match c.start_migration(*partition, *from, *to, reason) {
                Ok(id) => started.push(id),
                Err(_) => self.skipped += 1,
            }
        }
        self.pending = keep;
        started
    }

    /// Nothing pending, nothing running, leaders balanced.
    pub fn idle(&self, c: &Cluster) -> bool {
        self.pending.is_empty() && c.active_migrations().is_empty() && self.leaders_planned
    }

    /// Run everything to completion with no live traffic and no pacing
    /// (for worked examples and tests). Returns the flips done. Stops early
    /// when every pending move waits for a node that is out of reach.
    pub fn run_to_completion(&mut self, c: &mut Cluster) -> u64 {
        let mut flips = 0;
        for _ in 0..1_000_000 {
            self.start_ready(c);
            let active = c.active_migrations();
            if active.is_empty() {
                break;
            }
            for id in active {
                if let Advance::ReadyToFlip(_) = c.advance(id, self.cfg.chunk_bytes) {
                    if c.flip(id).is_ok() {
                        flips += 1;
                    }
                }
            }
        }
        flips
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::cluster::{placements, ClusterConfig, Op};

    fn filled(nodes: &[NodeId]) -> Cluster {
        let mut c = Cluster::new(ClusterConfig::default(), nodes).unwrap();
        for i in 0..2_000 {
            let k = format!("key-{i}");
            let p = c.partition_of(&k);
            let r = c.table().routes[p as usize].clone();
            c.handle(
                r.leader().unwrap(),
                &k,
                r.epoch,
                Op::Put {
                    value: "v".into(),
                    size: 100,
                },
            );
        }
        c
    }

    #[test]
    fn minimal_moves_put_about_a_fifth_on_the_new_node() {
        let mut c = filled(&[1, 2, 3, 4]);
        let before = placements(c.table());
        c.add_node(5);
        let mut rb = Rebalancer::new(RebalanceConfig::default());
        let planned = rb.replan(&c, "node added");
        assert_eq!(planned, 25); // 128 replicas / 5 = 25.6
        rb.run_to_completion(&mut c);
        let after = placements(c.table());
        let moved = before.difference(&after).count();
        assert_eq!(moved, 25);
        assert!(after.difference(&before).all(|&(n, _)| n == 5));
        let counts = c.replica_counts();
        assert!(
            counts.values().all(|&v| (25..=26).contains(&v)),
            "{counts:?}"
        );
        let leaders = c.leader_counts();
        assert!(
            leaders.values().all(|&v| (12..=13).contains(&v)),
            "{leaders:?}"
        );
        for i in 0..2_000 {
            assert!(c.read_authoritative(&format!("key-{i}")).is_some());
        }
    }

    #[test]
    fn mod_n_moves_most_replicas() {
        let mut c = filled(&[1, 2, 3, 4]);
        let before = placements(c.table());
        c.add_node(5);
        let mut rb = Rebalancer::new(RebalanceConfig {
            strategy: Strategy::ModN,
            ..RebalanceConfig::default()
        });
        rb.replan(&c, "node added");
        rb.run_to_completion(&mut c);
        let moved = before.difference(&placements(c.table())).count();
        assert!(moved >= 70, "{moved} of 128"); // against 25 for minimal moves
        for i in 0..2_000 {
            assert!(c.read_authoritative(&format!("key-{i}")).is_some());
        }
    }

    #[test]
    fn a_dead_node_is_rereplicated() {
        let mut c = filled(&[1, 2, 3, 4]);
        c.kill(2);
        c.tick(3_001);
        assert!(c.table().routes.iter().any(|r| r.replicas.len() == 1));
        let mut rb = Rebalancer::new(RebalanceConfig::default());
        rb.replan(&c, "node failed");
        rb.run_to_completion(&mut c);
        assert!(c
            .table()
            .routes
            .iter()
            .all(|r| r.replicas.len() == 2 && !r.replicas.contains(&2)));
        for i in 0..2_000 {
            assert!(c.read_authoritative(&format!("key-{i}")).is_some());
        }
    }

    #[test]
    fn a_drained_node_ends_up_empty() {
        let mut c = filled(&[1, 2, 3, 4, 5]);
        c.drain(3);
        let mut rb = Rebalancer::new(RebalanceConfig::default());
        rb.replan(&c, "node removed");
        assert!(rb
            .pending
            .iter()
            .all(|a| matches!(a, Action::Move { from: Some(3), .. })));
        rb.run_to_completion(&mut c);
        assert!(c
            .table()
            .routes
            .iter()
            .all(|r| r.replicas.len() == 2 && !r.replicas.contains(&3)));
        assert!(c.nodes()[&3].replicas.is_empty());
        for i in 0..2_000 {
            assert!(c.read_authoritative(&format!("key-{i}")).is_some());
        }
    }

    #[test]
    fn pacer_spaces_chunks() {
        let mut p = Pacer::new(Some(1_000_000)); // 1 MB/s
        assert_eq!(p.reserve(&[1, 2], 100_000, 0), 0);
        assert_eq!(p.reserve(&[2, 3], 100_000, 0), 100_000);
        assert_eq!(p.reserve(&[4], 1, 5), 5);
        let mut u = Pacer::new(None);
        assert_eq!(u.reserve(&[1], 1 << 30, 7), 7);
    }

    #[test]
    fn hot_spot_policy_prefers_a_leader_transfer() {
        let c = Cluster::new(
            ClusterConfig {
                partitions: 8,
                ..ClusterConfig::default()
            },
            &[1, 2, 3, 4],
        )
        .unwrap();
        let mut loads = vec![10u64; 8];
        loads[0] = 100; // p0 and p4: leader on n1
        loads[4] = 100;
        let mut pol = HotSpotPolicy::new(1.3, 0.1, 3);
        let d = pol.decide(c.table(), &c.live_nodes(), &loads);
        assert!(d.max_over_mean > 2.0);
        assert_eq!(
            d.action,
            Some(Action::TransferLeader {
                partition: 0,
                to: 2,
                reason: "hot spot".into()
            })
        );
        // One partition with all the load: no move helps.
        let mut loads = vec![10u64; 8];
        loads[0] = 300;
        let d = HotSpotPolicy::new(1.3, 0.1, 3).decide(c.table(), &c.live_nodes(), &loads);
        assert_eq!(d.action, None);
        assert!(d.note.contains("split the hot key"), "{}", d.note);
    }
}
