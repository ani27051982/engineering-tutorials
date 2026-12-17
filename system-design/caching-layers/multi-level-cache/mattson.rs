//! Hit-ratio curves from one pass over a trace: Mattson's stack algorithm.
//!
//! How big should each level be? Simulating an LRU cache at every
//! candidate size is slow. Mattson, Gecsei, Slutz and Traiger (1970)
//! noticed that LRU has the *inclusion property*: a cache of size `c`
//! always holds a subset of what a cache of size `c + 1` holds. So each
//! access has one number, its **stack distance** (the number of distinct
//! keys touched since the previous access to the same key, counting the key
//! itself), and the access hits in every LRU cache whose size is at least
//! that distance. One pass that records the histogram of distances gives
//! the hit ratio of *every* size at once:
//!
//! ```text
//! hit_ratio(c) = (accesses with distance <= c) / accesses
//! ```
//!
//! Counting distinct keys between two accesses naively is O(n) per access.
//! Here a Fenwick (binary indexed) tree marks, for each key, only the
//! position of its latest access; the distance is then a prefix-sum
//! difference, O(log n), so a million-access trace takes well under a
//! second.
//!
//! The curve is exact for LRU (checked against a real [`Lru`] in the
//! tests). W-TinyLFU does better than the curve at small sizes (it keeps
//! frequent keys an LRU would evict), so sizing from the LRU curve is
//! conservative. TTLs are ignored: they cap how long an entry can be
//! reused, which matters for L1 (see the README).
//!
//! [`size_levels`] uses two curves: one instance's stream for L1, and the
//! stream of L1 misses from every instance for L2.
//!
//! Author: Animesh Kumar Dubey

use crate::lru::Lru;
use crate::rng::IdMap;

/// A Fenwick tree of counts over positions `0..n`.
#[derive(Debug, Clone)]
struct Fenwick {
    t: Vec<i64>,
}

impl Fenwick {
    fn new(n: usize) -> Self {
        Fenwick { t: vec![0; n + 1] }
    }
    fn add(&mut self, i: usize, d: i64) {
        let mut i = i + 1;
        while i < self.t.len() {
            self.t[i] += d;
            i += i & i.wrapping_neg();
        }
    }
    /// Sum of positions `0..=i`.
    fn prefix(&self, i: usize) -> i64 {
        let mut i = i + 1;
        let mut s = 0;
        while i > 0 {
            s += self.t[i];
            i -= i & i.wrapping_neg();
        }
        s
    }
}

/// The stack-distance histogram of a trace.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StackDistances {
    /// `cumulative[d]` = accesses with distance `<= d` (index 0 is 0).
    cumulative: Vec<u64>,
    /// First accesses (infinite distance: they miss at every size).
    pub cold: u64,
    /// All accesses.
    pub total: u64,
}

/// Compute the stack distance of every access of `trace`.
pub fn stack_distances(trace: &[u64]) -> StackDistances {
    stack_distances_after(trace, 0)
}

/// Like [`stack_distances`], but the first `warm` accesses only fill the
/// stack and are not counted: a cache that was already warm (for example
/// L2 preloaded with the hottest items) instead of one that starts empty.
pub fn stack_distances_after(trace: &[u64], warm: usize) -> StackDistances {
    let n = trace.len();
    let mut bit = Fenwick::new(n);
    let mut last: IdMap<u64, usize> = IdMap::default();
    let mut hist: Vec<u64> = vec![0; 2];
    let mut cold = 0;
    for (t, &key) in trace.iter().enumerate() {
        match last.insert(key, t) {
            Some(p) if t < warm => bit.add(p, -1),
            None if t < warm => {}
            Some(p) => {
                // Distinct keys whose latest access is in (p, t), plus the
                // key itself.
                let between = bit.prefix(t.saturating_sub(1)) - bit.prefix(p);
                let d = between as usize + 1;
                if d >= hist.len() {
                    hist.resize(d + 1, 0);
                }
                hist[d] += 1;
                bit.add(p, -1);
            }
            None => cold += 1,
        }
        bit.add(t, 1);
    }
    let mut cumulative = Vec::with_capacity(hist.len());
    let mut run = 0;
    for h in hist {
        run += h;
        cumulative.push(run);
    }
    StackDistances {
        cumulative,
        cold,
        total: n.saturating_sub(warm) as u64,
    }
}

impl StackDistances {
    /// Accesses that hit in an LRU cache of `size` entries.
    pub fn hits(&self, size: usize) -> u64 {
        if size == 0 {
            return 0;
        }
        self.cumulative[size.min(self.cumulative.len() - 1)]
    }

    /// Hit ratio of an LRU cache of `size` entries.
    pub fn hit_ratio(&self, size: usize) -> f64 {
        self.hits(size) as f64 / self.total.max(1) as f64
    }

    /// Distinct keys in the trace (the size beyond which nothing improves);
    /// with a warm-up, the keys first seen after it.
    pub fn distinct(&self) -> u64 {
        self.cold
    }

    /// The best possible hit ratio (an unbounded cache): only cold misses.
    pub fn max_hit_ratio(&self) -> f64 {
        (self.total - self.cold) as f64 / self.total.max(1) as f64
    }

    /// The knee: the smallest size in `sizes` (ascending) after which
    /// doubling the size adds less than `min_gain` to the hit ratio.
    pub fn knee(&self, sizes: &[usize], min_gain: f64) -> usize {
        for &s in sizes {
            if self.hit_ratio(2 * s) - self.hit_ratio(s) < min_gain {
                return s;
            }
        }
        *sizes.last().expect("sizes")
    }
}

/// Hits of a real LRU cache of `size` entries on `trace` (to check the
/// curve).
pub fn lru_hits(trace: &[u64], size: usize) -> u64 {
    let mut l = Lru::new(size);
    let mut hits = 0;
    for &k in trace {
        if l.get(k).is_some() {
            hits += 1;
        } else {
            l.insert(k, ());
        }
    }
    hits
}

/// The per-level sizing decision.
#[derive(Debug, Clone, PartialEq)]
pub struct LevelSizing {
    /// L1 entries per instance (the knee of the L1 curve).
    pub l1_size: usize,
    /// L1 hit ratio at that size.
    pub l1_hit_ratio: f64,
    /// Reads per second that reach L2 (all instances).
    pub l2_reads_per_s: f64,
    /// L2 entries (distinct keys, before replication) to keep the database
    /// under its budget.
    pub l2_size: usize,
    /// L2 hit ratio at that size (of the reads that reach it).
    pub l2_hit_ratio: f64,
    /// Database reads per second left at these sizes.
    pub db_reads_per_s: f64,
}

/// Choose the sizes: L1 at the knee of one instance's curve, then L2 as the
/// smallest candidate size that keeps database reads under
/// `db_budget_per_s`, from the curve of the stream of L1 misses.
///
/// `instance_trace` is one instance's reads; `global_trace` is every read
/// in time order with the instance that made it; `reads_per_s` is the
/// fleet's read rate.
#[allow(clippy::too_many_arguments)]
pub fn size_levels(
    instance_trace: &[u64],
    global_trace: &[(u16, u64)],
    instances: usize,
    reads_per_s: f64,
    l1_sizes: &[usize],
    l2_sizes: &[usize],
    min_gain: f64,
    db_budget_per_s: f64,
) -> (LevelSizing, StackDistances, StackDistances) {
    let l1_curve = stack_distances(instance_trace);
    let l1_size = l1_curve.knee(l1_sizes, min_gain);
    let misses = l1_miss_stream(global_trace, instances, l1_size);
    let l2_curve = stack_distances(&misses);
    let miss_share = misses.len() as f64 / global_trace.len().max(1) as f64;
    let l2_reads_per_s = reads_per_s * miss_share;
    let db_at = |s: usize| l2_reads_per_s * (1.0 - l2_curve.hit_ratio(s));
    let l2_size = l2_sizes
        .iter()
        .copied()
        .find(|&s| db_at(s) <= db_budget_per_s)
        .unwrap_or(*l2_sizes.last().expect("sizes"));
    (
        LevelSizing {
            l1_size,
            l1_hit_ratio: 1.0 - miss_share,
            l2_reads_per_s,
            l2_size,
            l2_hit_ratio: l2_curve.hit_ratio(l2_size),
            db_reads_per_s: db_at(l2_size),
        },
        l1_curve,
        l2_curve,
    )
}

/// The keys that miss an LRU L1 of `l1_size` entries on each instance, in
/// time order: the stream L2 sees.
pub fn l1_miss_stream(global_trace: &[(u16, u64)], instances: usize, l1_size: usize) -> Vec<u64> {
    let mut l1s: Vec<Lru<()>> = (0..instances).map(|_| Lru::new(l1_size)).collect();
    let mut out = Vec::new();
    for &(i, k) in global_trace {
        let l = &mut l1s[i as usize];
        if l.get(k).is_none() {
            l.insert(k, ());
            out.push(k);
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn warm_accesses_fill_the_stack_but_are_not_counted() {
        let trace = [1, 2, 3, 1, 2, 3, 4];
        let sd = stack_distances_after(&trace, 3);
        assert_eq!(sd.total, 4);
        assert_eq!(sd.cold, 1, "only key 4 is new after the warm-up");
        assert_eq!(sd.hits(3), 3);
        assert_eq!(sd.hits(2), 0);
        assert_eq!(stack_distances_after(&trace, 0), stack_distances(&trace));
    }
    use crate::rng::{SplitMix64, Zipf};

    #[test]
    fn textbook_distances() {
        // a b c a b b d a
        let t = [1, 2, 3, 1, 2, 2, 4, 1];
        let sd = stack_distances(&t);
        assert_eq!((sd.cold, sd.total, sd.distinct()), (4, 8, 4));
        // distances: a=3, b=3, b=1, a=3
        assert_eq!(sd.hits(1), 1);
        assert_eq!(sd.hits(2), 1);
        assert_eq!(sd.hits(3), 4);
        assert_eq!(sd.hits(100), 4);
        assert_eq!(sd.hits(0), 0);
        assert!((sd.max_hit_ratio() - 0.5).abs() < 1e-12);
    }

    #[test]
    fn the_curve_equals_a_real_lru_at_every_size() {
        let z = Zipf::new(5_000, 0.9);
        let mut r = SplitMix64::new(11);
        let trace: Vec<u64> = (0..50_000).map(|_| z.sample(&mut r)).collect();
        let sd = stack_distances(&trace);
        for size in [1, 2, 10, 100, 500, 1_000, 4_999, 10_000] {
            assert_eq!(sd.hits(size), lru_hits(&trace, size), "size {size}");
        }
        // Monotone, and the knee is where the curve flattens.
        let sizes = [64, 128, 256, 512, 1024, 2048, 4096];
        for w in sizes.windows(2) {
            assert!(sd.hit_ratio(w[0]) <= sd.hit_ratio(w[1]));
        }
        let k = sd.knee(&sizes, 0.02);
        assert!(sizes.contains(&k));
        assert!(sd.hit_ratio(2 * k) - sd.hit_ratio(k) < 0.02);
    }

    #[test]
    fn sizing_puts_l2_on_the_l1_miss_stream() {
        let z = Zipf::new(20_000, 0.9);
        let mut r = SplitMix64::new(5);
        let global: Vec<(u16, u64)> = (0..100_000)
            .map(|_| ((r.below(10)) as u16, z.sample(&mut r)))
            .collect();
        let one: Vec<u64> = global
            .iter()
            .filter(|(i, _)| *i == 0)
            .map(|(_, k)| *k)
            .collect();
        let (s, l1, l2) = size_levels(
            &one,
            &global,
            10,
            10_000.0,
            &[100, 200, 400, 800],
            &[500, 1_000, 2_000, 4_000, 8_000],
            0.03,
            1_500.0,
        );
        assert!(s.l1_hit_ratio > 0.0 && s.l1_hit_ratio < l1.max_hit_ratio() + 1e-9);
        assert!(s.db_reads_per_s <= 1_500.0 || s.l2_size == 8_000);
        assert!(l2.total < 100_000, "L2 sees only L1 misses");
        assert_eq!(
            l1_miss_stream(&global, 10, 0).len(),
            100_000,
            "no L1: every read reaches L2"
        );
    }
}
