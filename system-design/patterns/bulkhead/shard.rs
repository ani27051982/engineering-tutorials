//! Bulkheads at the infrastructure level: cells and shuffle sharding.
//!
//! A bulkhead inside one process protects one dependency from another. A
//! fleet needs the same idea one level up: which *workers* can one tenant
//! reach? If every tenant can reach every worker, one tenant whose requests
//! crash a worker (a "poison pill") or who floods the fleet can take down
//! everybody.
//!
//! * **Cells** ([`CellRouter`]): split the workers into `c` independent
//!   cells and pin each tenant to one cell through a directory. A bad
//!   tenant can only hurt its own cell: `1/c` of the tenants. The
//!   directory is what makes rebalancing cheap: adding a cell moves only the
//!   tenants you choose to move, and a noisy tenant can be moved into a
//!   cell of its own (quarantine).
//! * **Shuffle sharding** ([`ShuffleSharder`]): give each tenant its own
//!   random set of `k` out of `n` workers. Two tenants share *all* their
//!   workers only if they drew the same set, with probability
//!   `1 / C(n, k)`. With 8 workers and shards of 2 that is 1 in 28 (3.6%),
//!   against 1 in 4 (25%) for 4 cells of 2 workers built from the same 8
//!   machines. With 100 workers and shards of 5 it is 1 in 75,287,520.
//!
//! [`overlap_distribution`] gives the exact probability that a random
//! other tenant shares exactly `m` workers:
//! `C(k, m) * C(n - k, k - m) / C(n, k)` (the hypergeometric law), and
//! [`blast_radius`] counts, for a real assignment, how many tenants lose
//! all, some or none of their workers when one tenant's workers fail.
//!
//! Author: Animesh Kumar Dubey

use crate::rng::{hash_str, mix, SplitMix64};
use std::collections::BTreeMap;

/// `C(n, k)` exactly (0 when `k > n`).
pub fn binomial(n: u64, k: u64) -> u128 {
    if k > n {
        return 0;
    }
    let k = k.min(n - k);
    let mut r: u128 = 1;
    for i in 0..k {
        // r * (n - i) is divisible by (i + 1) at every step.
        r = r * (n - i) as u128 / (i + 1) as u128;
    }
    r
}

/// For shards of `k` out of `n` workers, the probability that a random
/// other shard shares exactly `m` workers, for `m = 0..=k`, as exact
/// fractions `(numerator, denominator)`.
pub fn overlap_distribution(n: u64, k: u64) -> Vec<(u128, u128)> {
    let total = binomial(n, k);
    (0..=k)
        .map(|m| (binomial(k, m) * binomial(n - k, k - m), total))
        .collect()
}

/// The probability that a random other tenant shares *every* worker
/// (`1 / C(n, k)`).
pub fn full_overlap(n: u64, k: u64) -> f64 {
    1.0 / binomial(n, k) as f64
}

/// The probability that a random other tenant shares *at least one* worker.
pub fn any_overlap(n: u64, k: u64) -> f64 {
    1.0 - binomial(n - k, k) as f64 / binomial(n, k) as f64
}

/// Assigns each tenant a shuffle shard of `k` distinct workers out of `n`.
///
/// The shard is a pure function of the tenant name and a seed, so every
/// router in the fleet computes the same shard without coordination.
#[derive(Debug, Clone)]
pub struct ShuffleSharder {
    /// Workers in the fleet.
    pub n: usize,
    /// Workers per shard.
    pub k: usize,
    /// Changing the seed reshuffles everybody.
    pub seed: u64,
}

impl ShuffleSharder {
    /// Shards of `k` out of `n` workers.
    pub fn new(n: usize, k: usize, seed: u64) -> Self {
        assert!(k >= 1 && k <= n, "need 1 <= k <= n");
        ShuffleSharder { n, k, seed }
    }

    /// The tenant's workers, sorted.
    pub fn shard(&self, tenant: &str) -> Vec<usize> {
        let mut rng = SplitMix64::new(mix(hash_str(tenant) ^ self.seed));
        // Partial Fisher-Yates: the first k of a shuffled 0..n.
        let mut pool: Vec<usize> = (0..self.n).collect();
        for i in 0..self.k {
            let j = i + rng.below((self.n - i) as u64) as usize;
            pool.swap(i, j);
        }
        let mut s = pool[..self.k].to_vec();
        s.sort_unstable();
        s
    }

    /// Distinct shards possible.
    pub fn combinations(&self) -> u128 {
        binomial(self.n as u64, self.k as u64)
    }
}

/// How many tenants lose all, some or none of their workers.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Blast {
    /// Tenants (other than the culprit) whose every worker failed.
    pub all_lost: usize,
    /// Tenants who lost some but not all of their workers.
    pub some_lost: usize,
    /// Tenants who lost none.
    pub untouched: usize,
}

/// Given each tenant's workers and the set of failed workers, count the
/// tenants (excluding `culprit`) in each class.
pub fn blast_radius(
    assignment: &BTreeMap<String, Vec<usize>>,
    failed: &[usize],
    culprit: &str,
) -> Blast {
    let mut b = Blast::default();
    for (t, ws) in assignment {
        if t == culprit {
            continue;
        }
        let lost = ws.iter().filter(|w| failed.contains(w)).count();
        if lost == ws.len() {
            b.all_lost += 1;
        } else if lost > 0 {
            b.some_lost += 1;
        } else {
            b.untouched += 1;
        }
    }
    b
}

/// A cell: a group of workers, and the tenants pinned to it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Cell {
    /// The cell's workers.
    pub workers: Vec<usize>,
    /// True for a cell that takes no new tenants (a quarantine cell).
    pub dedicated: bool,
}

/// A tenant directory: tenant -> cell, with placement, moves and
/// quarantine. The directory (not a hash) is the source of truth, so adding
/// a cell moves nobody until you say so.
#[derive(Debug, Clone)]
pub struct CellRouter {
    cells: Vec<Cell>,
    map: BTreeMap<String, usize>,
    version: u64,
    next_worker: usize,
}

/// One tenant moved from one cell to another.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Move {
    /// The tenant.
    pub tenant: String,
    /// Old cell.
    pub from: usize,
    /// New cell.
    pub to: usize,
}

impl CellRouter {
    /// `cells` cells of `workers_per_cell` workers each (workers numbered
    /// from 0).
    pub fn new(cells: usize, workers_per_cell: usize) -> Self {
        let mut r = CellRouter {
            cells: Vec::new(),
            map: BTreeMap::new(),
            version: 0,
            next_worker: 0,
        };
        for _ in 0..cells {
            r.add_cell(workers_per_cell, false);
        }
        r.version = 0;
        r
    }

    /// Add a cell; returns its index. Nobody moves.
    pub fn add_cell(&mut self, workers: usize, dedicated: bool) -> usize {
        let ws = (self.next_worker..self.next_worker + workers).collect();
        self.next_worker += workers;
        self.cells.push(Cell {
            workers: ws,
            dedicated,
        });
        self.version += 1;
        self.cells.len() - 1
    }

    /// Every cell.
    pub fn cells(&self) -> &[Cell] {
        &self.cells
    }

    /// The directory's version (bumped by every change), so a router can
    /// refuse to go back to an older copy of the map.
    pub fn version(&self) -> u64 {
        self.version
    }

    /// Tenants per cell.
    pub fn load(&self) -> Vec<usize> {
        let mut l = vec![0; self.cells.len()];
        for c in self.map.values() {
            l[*c] += 1;
        }
        l
    }

    /// How many tenants the directory knows.
    pub fn tenants(&self) -> usize {
        self.map.len()
    }

    /// The cell of a known tenant.
    pub fn cell_of(&self, tenant: &str) -> Option<usize> {
        self.map.get(tenant).copied()
    }

    /// Place a new tenant in the least loaded shared cell (lowest index on
    /// ties), or return its existing cell.
    pub fn place(&mut self, tenant: &str) -> usize {
        if let Some(c) = self.map.get(tenant) {
            return *c;
        }
        let load = self.load();
        let c = (0..self.cells.len())
            .filter(|c| !self.cells[*c].dedicated)
            .min_by_key(|c| (load[*c], *c))
            .expect("at least one shared cell");
        self.map.insert(tenant.to_string(), c);
        self.version += 1;
        c
    }

    /// Move `tenant` to cell `to`.
    pub fn move_tenant(&mut self, tenant: &str, to: usize) -> Option<Move> {
        let from = *self.map.get(tenant)?;
        if from == to {
            return None;
        }
        self.map.insert(tenant.to_string(), to);
        self.version += 1;
        Some(Move {
            tenant: tenant.to_string(),
            from,
            to,
        })
    }

    /// Move tenants from the fullest shared cell to the emptiest one until
    /// no shared cell has more than one tenant above another. Moves the
    /// tenants that sort first in each cell (deterministic).
    pub fn rebalance(&mut self) -> Vec<Move> {
        let mut moves = Vec::new();
        loop {
            let load = self.load();
            let shared: Vec<usize> = (0..self.cells.len())
                .filter(|c| !self.cells[*c].dedicated)
                .collect();
            let hi = *shared
                .iter()
                .max_by_key(|c| (load[**c], usize::MAX - **c))
                .unwrap();
            let lo = *shared.iter().min_by_key(|c| (load[**c], **c)).unwrap();
            if load[hi] <= load[lo] + 1 {
                return moves;
            }
            let t = self
                .map
                .iter()
                .find(|(_, c)| **c == hi)
                .map(|(t, _)| t.clone())
                .unwrap();
            moves.extend(self.move_tenant(&t, lo));
        }
    }

    /// Give `tenant` a new cell of its own with `workers` workers, so it
    /// can no longer hurt anybody (and nobody new is placed there).
    pub fn quarantine(&mut self, tenant: &str, workers: usize) -> Option<Move> {
        let c = self.add_cell(workers, true);
        self.move_tenant(tenant, c)
    }

    /// Each tenant's workers (for [`blast_radius`]).
    pub fn assignment(&self) -> BTreeMap<String, Vec<usize>> {
        self.map
            .iter()
            .map(|(t, c)| (t.clone(), self.cells[*c].workers.clone()))
            .collect()
    }
}

/// How many of `tenants` change cell when cells are chosen by
/// `hash(tenant) % cells` and the count goes from `from` to `to`: the cost
/// of routing by a hash instead of a directory.
pub fn hash_mod_moves(tenants: &[String], from: u64, to: u64) -> usize {
    tenants
        .iter()
        .filter(|t| hash_str(t) % from != hash_str(t) % to)
        .count()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn binomials() {
        assert_eq!(binomial(8, 2), 28);
        assert_eq!(binomial(100, 5), 75_287_520);
        assert_eq!(binomial(5, 0), 1);
        assert_eq!(binomial(3, 5), 0);
        assert_eq!(binomial(60, 30), 118_264_581_564_861_424);
    }

    #[test]
    fn overlap_distribution_sums_to_one_and_matches_brute_force() {
        for (n, k) in [(8u64, 2u64), (8, 3), (10, 4), (12, 2)] {
            let d = overlap_distribution(n, k);
            let total: u128 = d.iter().map(|(a, _)| a).sum();
            assert_eq!(total, d[0].1);
            // Brute force: fix shard {0..k} and enumerate every other shard.
            let mut counts = vec![0u128; k as usize + 1];
            for mask in 0u32..(1 << n) {
                if mask.count_ones() as u64 != k {
                    continue;
                }
                let shared = (mask & ((1 << k) - 1)).count_ones() as usize;
                counts[shared] += 1;
            }
            let numerators: Vec<u128> = d.iter().map(|(a, _)| *a).collect();
            assert_eq!(numerators, counts, "n={n} k={k}");
        }
        assert!((full_overlap(8, 2) - 1.0 / 28.0).abs() < 1e-15);
        assert!((any_overlap(8, 2) - 13.0 / 28.0).abs() < 1e-15);
    }

    #[test]
    fn shards_are_stable_distinct_and_spread() {
        let s = ShuffleSharder::new(8, 2, 42);
        assert_eq!(s.shard("tenant-7"), s.shard("tenant-7"));
        let mut per_worker = [0usize; 8];
        let mut distinct = std::collections::BTreeSet::new();
        for t in 0..2_800 {
            let sh = s.shard(&format!("tenant-{t}"));
            assert_eq!(sh.len(), 2);
            assert!(sh[0] < sh[1]);
            for w in &sh {
                per_worker[*w] += 1;
            }
            distinct.insert(sh);
        }
        assert_eq!(distinct.len(), 28, "every pair is used");
        for c in per_worker {
            assert!((600..800).contains(&c), "{per_worker:?}");
        }
        assert_eq!(s.combinations(), 28);
    }

    #[test]
    fn full_overlap_frequency_matches_the_formula() {
        // 10,000 tenants on 8 workers, shards of 2: about 1/28 share tenant
        // 0's shard exactly.
        let s = ShuffleSharder::new(8, 2, 1);
        let mine = s.shard("tenant-0");
        let same = (1..10_000)
            .filter(|t| s.shard(&format!("tenant-{t}")) == mine)
            .count();
        let expected = 9_999.0 / 28.0;
        assert!(
            (same as f64 - expected).abs() < 3.0 * expected.sqrt(),
            "{same}"
        );
    }

    #[test]
    fn blast_radius_counts_classes() {
        let mut a = BTreeMap::new();
        a.insert("bad".to_string(), vec![0, 1]);
        a.insert("same".to_string(), vec![0, 1]);
        a.insert("half".to_string(), vec![1, 2]);
        a.insert("clear".to_string(), vec![2, 3]);
        let b = blast_radius(&a, &[0, 1], "bad");
        assert_eq!(
            b,
            Blast {
                all_lost: 1,
                some_lost: 1,
                untouched: 1
            }
        );
    }

    #[test]
    fn cell_directory_places_rebalances_and_quarantines() {
        let mut r = CellRouter::new(2, 2);
        assert_eq!(r.version(), 0);
        for t in 0..6 {
            r.place(&format!("t{t}"));
        }
        assert_eq!(r.load(), vec![3, 3]);
        assert_eq!(r.place("t0"), 0, "placing again keeps the cell");
        let c = r.add_cell(2, false);
        assert_eq!(
            (c, r.load()),
            (2, vec![3, 3, 0]),
            "adding a cell moves nobody"
        );
        let moves = r.rebalance();
        assert_eq!(moves.len(), 2);
        assert_eq!(r.load(), vec![2, 2, 2]);
        let q = r.quarantine("t5", 1).unwrap();
        assert_eq!(q.to, 3);
        assert!(r.cells()[3].dedicated);
        assert_eq!(r.assignment()["t5"], vec![6]);
        // New tenants never land in the quarantine cell.
        for t in 6..20 {
            assert_ne!(r.place(&format!("t{t}")), 3);
        }
        assert!(r.version() > 0);
        assert_eq!(r.move_tenant("t0", r.cell_of("t0").unwrap()), None);
        assert_eq!(r.move_tenant("nobody", 0), None);
    }

    #[test]
    fn hash_mod_moves_most_tenants() {
        let tenants: Vec<String> = (0..1_000).map(|t| format!("tenant-{t}")).collect();
        let moved = hash_mod_moves(&tenants, 4, 5);
        // About 4/5 of the keys change their residue.
        assert!((750..850).contains(&moved), "{moved}");
    }
}
