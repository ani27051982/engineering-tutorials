//! Quorum arithmetic, checked by enumeration rather than asserted.
//!
//! With `N` copies, a write acknowledged by `W` replicas and a read that
//! asks `R` replicas share at least one replica in every possible choice of
//! sets exactly when `R + W > N` (pigeonhole). [`overlap`] counts, over every
//! pair of sets, how many pairs intersect: 100% when `R + W > N`, less
//! otherwise (that remainder is the chance of a stale read when replicas
//! are behind).
//!
//! Consistency levels are sets too: [`guaranteed_overlap`] enumerates every
//! set of replicas that satisfies a write level from one region and every
//! set that satisfies a read level from another, and reports whether all
//! pairs intersect. With `rf = [3, 2]`: QUORUM + QUORUM always overlaps;
//! LOCAL_QUORUM + LOCAL_QUORUM overlaps only when both clients are in the
//! same region (2 + 2 > 3 locally, but 2 + 2 is not more than 5 globally).
//!
//! Author: Animesh Kumar Dubey

use crate::cluster::Cl;
use crate::version::NodeId;

/// Over all `C(n, w) * C(n, r)` pairs of a write set and a read set: how
/// many pairs there are, and how many share a replica.
pub fn overlap(n: usize, r: usize, w: usize) -> (u64, u64) {
    assert!(n <= 16 && r <= n && w <= n, "small n only");
    let sets = |k: usize| -> Vec<u32> {
        (0u32..1 << n)
            .filter(|s| s.count_ones() as usize == k)
            .collect()
    };
    let (ws, rs) = (sets(w), sets(r));
    let mut total = 0;
    let mut hit = 0;
    for a in &ws {
        for b in &rs {
            total += 1;
            hit += u64::from(a & b != 0);
        }
    }
    (total, hit)
}

/// Every set of replicas (as a bitmask over `region_of`) that satisfies
/// `cl` for a coordinator in `region`.
pub fn satisfying_sets(cl: Cl, region: usize, region_of: &[usize], rf: &[usize]) -> Vec<u32> {
    let n = region_of.len();
    (0u32..1 << n)
        .filter(|&s| {
            let members: Vec<NodeId> = (0..n).filter(|i| s & (1 << i) != 0).collect();
            cl.satisfied(&members, |m| region_of[m], rf, region)
        })
        .collect()
}

/// Does every write set meeting `(write_cl, write_region)` intersect every
/// read set meeting `(read_cl, read_region)`? If not, returns a pair that
/// does not (write set, read set) as node lists.
pub fn guaranteed_overlap(
    write_cl: Cl,
    write_region: usize,
    read_cl: Cl,
    read_region: usize,
    region_of: &[usize],
    rf: &[usize],
) -> Result<(), (Vec<NodeId>, Vec<NodeId>)> {
    let ws = satisfying_sets(write_cl, write_region, region_of, rf);
    let rs = satisfying_sets(read_cl, read_region, region_of, rf);
    let list =
        |s: u32| -> Vec<NodeId> { (0..region_of.len()).filter(|i| s & (1 << i) != 0).collect() };
    // Report the smallest counter-example (fewest nodes), first in order.
    let mut best: Option<(u32, u32)> = None;
    for &w in &ws {
        for &r in &rs {
            if w & r == 0 {
                let size = w.count_ones() + r.count_ones();
                if best.is_none_or(|(bw, br)| size < bw.count_ones() + br.count_ones()) {
                    best = Some((w, r));
                }
            }
        }
    }
    match best {
        None => Ok(()),
        Some((w, r)) => Err((list(w), list(r))),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn r_plus_w_greater_than_n_is_exactly_full_overlap() {
        for n in 1..=6 {
            for r in 1..=n {
                for w in 1..=n {
                    let (total, hit) = overlap(n, r, w);
                    assert_eq!(hit == total, r + w > n, "n={n} r={r} w={w}");
                }
            }
        }
        // N = 5, R = W = 2: 100 pairs, 30 of them disjoint.
        assert_eq!(overlap(5, 2, 2), (100, 70));
    }

    #[test]
    fn levels_across_two_regions() {
        let region_of = [0, 0, 0, 1, 1];
        let rf = [3, 2];
        let ok = |w, wr, r, rr| guaranteed_overlap(w, wr, r, rr, &region_of, &rf).is_ok();
        assert!(ok(Cl::Quorum, 0, Cl::Quorum, 1));
        assert!(ok(Cl::All, 1, Cl::One, 0));
        assert!(ok(Cl::One, 0, Cl::All, 1));
        assert!(ok(Cl::LocalQuorum, 0, Cl::LocalQuorum, 0));
        assert!(ok(Cl::LocalQuorum, 1, Cl::LocalQuorum, 1));
        assert!(!ok(Cl::LocalQuorum, 0, Cl::LocalQuorum, 1));
        assert!(!ok(Cl::One, 0, Cl::Quorum, 0));
        // The smallest counter-example for LOCAL_QUORUM across regions:
        // written on two us-east nodes, read from the two eu-west ones.
        assert_eq!(
            guaranteed_overlap(Cl::LocalQuorum, 0, Cl::LocalQuorum, 1, &region_of, &rf),
            Err((vec![0, 1], vec![3, 4]))
        );
        assert_eq!(satisfying_sets(Cl::All, 0, &region_of, &rf), vec![0b11111]);
    }
}
