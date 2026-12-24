//! The seeded request traces every policy is compared on.
//!
//! A trace is a list of [`Item`]s in the order they are read: which object,
//! how big it is and how long the database needs to rebuild it. The same
//! workload and seed always give the same trace, so two policies differ only
//! in what they kept.
//!
//! All of them are synthetic. They isolate one behaviour each, which real
//! traffic never does, so treat the results as an explanation of the
//! mechanisms and replay your own trace before choosing a policy.
//!
//! Author: Animesh Kumar Dubey

use crate::policy::Item;
use crate::rng::{exp, ln, unit, SplitMix64, Zipf};
use std::collections::VecDeque;

/// Objects in the popular catalogue of every trace.
pub const CATALOGUE: u64 = 20_000;
/// Size of an object in the traces where every object has the same size.
pub const FLAT_SIZE: u64 = 1_000;
/// Rebuild time of an object where every object costs the same.
pub const FLAT_COST_US: u64 = 5_000;
/// Keys above this are read by scans and crawlers, not by users.
pub const COLD_BASE: u64 = 1_000_000;

const ZIPF_S: f64 = 0.9;
/// Reads between the two reads of a cold object in [`Workload::Twice`].
const TWICE_GAP: usize = 1_500;

/// A kind of traffic.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Workload {
    /// Zipf popularity that never changes; equal sizes and costs.
    Zipf,
    /// Half of the reads ask for an object nobody asks for again.
    OneHit,
    /// A batch job reads the same 10,000 cold rows in order, mixed with the
    /// users' reads, during the second half of every fifth of the trace.
    Scan,
    /// The set of popular objects changes completely every fifth.
    Shift,
    /// Half of the reads go to new objects read exactly twice, about 1,500
    /// reads apart.
    Twice,
    /// Sizes from 200 B to 200 KB and rebuild times from 1 ms to 2 s,
    /// independent of each other and of popularity.
    Mixed,
}

impl Workload {
    /// Every workload, in the order of the report tables.
    pub const ALL: [Workload; 6] = [
        Workload::Zipf,
        Workload::OneHit,
        Workload::Scan,
        Workload::Shift,
        Workload::Twice,
        Workload::Mixed,
    ];

    /// The name used in reports.
    pub fn as_str(self) -> &'static str {
        match self {
            Workload::Zipf => "zipf",
            Workload::OneHit => "one-hit heavy",
            Workload::Scan => "scan",
            Workload::Shift => "shifting popularity",
            Workload::Twice => "read twice",
            Workload::Mixed => "mixed sizes and costs",
        }
    }

    /// The object behind `key` in this workload.
    pub fn item(self, key: u64) -> Item {
        match self {
            Workload::Mixed => Item::new(key, mixed_size(key), mixed_cost_us(key)),
            _ => Item::new(key, FLAT_SIZE, FLAT_COST_US),
        }
    }

    /// Bytes of the whole popular catalogue, the base for cache sizes.
    pub fn catalogue_bytes(self) -> u64 {
        (1..=CATALOGUE).map(|k| self.item(k).size).sum()
    }

    /// `n` reads.
    pub fn trace(self, n: usize, seed: u64) -> Vec<Item> {
        let zipf = Zipf::new(CATALOGUE, ZIPF_S);
        let mut rng = SplitMix64::new(seed);
        let phase = (n / 5).max(1);
        let mut cold = 0;
        let mut waiting: VecDeque<(u64, usize)> = VecDeque::new();
        (0..n)
            .map(|i| {
                let key = match self {
                    Workload::OneHit if rng.chance(0.5) => {
                        cold += 1;
                        COLD_BASE + cold
                    }
                    Workload::Scan if i % phase >= phase / 2 && rng.chance(0.5) => {
                        cold += 1;
                        COLD_BASE + cold % 10_000
                    }
                    Workload::Twice if rng.chance(0.5) => match waiting.front() {
                        Some(&(key, at)) if i >= at + TWICE_GAP => {
                            waiting.pop_front();
                            key
                        }
                        _ => {
                            cold += 1;
                            waiting.push_back((COLD_BASE + cold, i));
                            COLD_BASE + cold
                        }
                    },
                    // Another part of the catalogue is popular in each phase.
                    Workload::Shift => shifted(zipf.sample(&mut rng), (i / phase) as u64),
                    _ => zipf.sample(&mut rng),
                };
                self.item(key)
            })
            .collect()
    }
}

/// The key that has popularity `rank` in `phase`: the ranking moves on by a
/// fifth of the catalogue each time.
pub fn shifted(rank: u64, phase: u64) -> u64 {
    (rank - 1 + phase * (CATALOGUE / 5)) % CATALOGUE + 1
}

/// A number between `low` and `high`, uniform on a log scale: as many items
/// between 1 KB and 10 KB as between 10 KB and 100 KB.
fn log_uniform(u: f64, low: f64, high: f64) -> u64 {
    exp(ln(low) + u * ln(high / low)) as u64
}

/// The size of object `key` in the mixed workload, 200 B to 200 KB.
pub fn mixed_size(key: u64) -> u64 {
    log_uniform(unit(key, 0x51_2E), 200.0, 200_000.0)
}

/// The rebuild time of object `key` in the mixed workload, 1 ms to 2 s.
pub fn mixed_cost_us(key: u64) -> u64 {
    log_uniform(unit(key, 0xC0_57), 1_000.0, 2_000_000.0)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashMap;

    const N: usize = 50_000;

    fn counts(trace: &[Item]) -> HashMap<u64, usize> {
        let mut m = HashMap::new();
        for i in trace {
            *m.entry(i.key).or_insert(0) += 1;
        }
        m
    }

    fn cold(trace: &[Item]) -> Vec<Item> {
        let mut t = trace.to_vec();
        t.retain(|i| i.key > COLD_BASE);
        t
    }

    #[test]
    fn a_trace_depends_only_on_its_seed() {
        for w in Workload::ALL {
            assert_eq!(w.trace(2_000, 1), w.trace(2_000, 1), "{}", w.as_str());
            assert_ne!(w.trace(2_000, 1), w.trace(2_000, 2), "{}", w.as_str());
        }
    }

    #[test]
    fn cold_keys_repeat_as_each_workload_says() {
        assert!(cold(&Workload::Zipf.trace(N, 1)).is_empty());
        let one_hit = cold(&Workload::OneHit.trace(N, 1));
        assert!((24_000..26_000).contains(&one_hit.len()));
        assert!(counts(&one_hit).values().all(|&n| n == 1));
        // A scan is on for half of each phase and takes half of the reads.
        let scan = cold(&Workload::Scan.trace(N, 1));
        assert!((12_000..13_000).contains(&scan.len()), "{}", scan.len());
        assert!(scan.iter().all(|i| i.key < COLD_BASE + 10_000));
        assert_eq!(counts(&scan).values().max(), Some(&2), "rows repeat");
    }

    #[test]
    fn read_twice_means_two_reads_about_1500_apart() {
        let trace = Workload::Twice.trace(N, 1);
        assert!(counts(&cold(&trace)).values().all(|&n| n <= 2));
        let mut first = HashMap::new();
        let mut gaps = Vec::new();
        for (i, item) in trace.iter().enumerate().filter(|(_, x)| x.key > COLD_BASE) {
            if let Some(at) = first.insert(item.key, i) {
                gaps.push(i - at);
            }
        }
        let mean = gaps.iter().sum::<usize>() / gaps.len();
        assert!((1_500..1_700).contains(&mean), "mean gap {mean}");
    }

    #[test]
    fn popularity_moves_to_other_keys_each_phase() {
        assert_eq!((shifted(1, 0), shifted(1, 1)), (1, 4_001));
        assert_eq!(shifted(CATALOGUE, 1), 4_000);
        let trace = Workload::Shift.trace(N, 1);
        let top = |t: &[Item]| counts(t).into_iter().max_by_key(|&(_, n)| n).unwrap().0;
        assert_eq!(
            (top(&trace[..N / 5]), top(&trace[N / 5..2 * N / 5])),
            (1, 4_001)
        );
    }

    #[test]
    fn mixed_items_keep_their_size_and_cost() {
        let items: Vec<Item> = (1..=CATALOGUE).map(|k| Workload::Mixed.item(k)).collect();
        assert!(items.iter().all(|i| (200..=200_000).contains(&i.size)));
        assert!(items
            .iter()
            .all(|i| (1_000..=2_000_000).contains(&i.cost_us)));
        // Log-uniform: a third of the items in each factor of ten.
        let small = items.iter().filter(|i| i.size < 2_000).count();
        assert!((6_300..7_000).contains(&small), "{small}");
        assert_eq!(Workload::Zipf.catalogue_bytes(), 20_000_000);
    }
}
