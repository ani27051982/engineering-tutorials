//! # Binary search on the answer
//!
//! Binary search does not need an array: it needs a yes/no question that is
//! true for every candidate up to some point and false after it (or the
//! other way round). Search the range of possible *answers* for that point.
//! Three worked examples:
//!
//! * [`integer_sqrt`]: largest `r` with `r * r <= n`.
//! * [`ship_within_days`]: smallest ship capacity that delivers every
//!   package, in order, within a number of days.
//! * [`min_eating_speed`] ("Koko eating bananas"): smallest eating speed
//!   that finishes every pile within `h` hours.
//!
//! All three follow one template: a range `[lo, hi]` known to hold the
//! answer, a monotonic `feasible(x)` check, and a loop that keeps the
//! answer inside the range while halving it.
//!
//! Author: Animesh Kumar Dubey

use std::cmp::Ordering;
use std::fmt;

/// Why [`ship_within_days`] or [`min_eating_speed`] has no answer.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AnswerSearchError {
    /// No packages or piles were given.
    Empty,
    /// Every package and pile must be at least 1; this one is 0.
    ZeroSize {
        /// Position of the offending value in the input.
        index: usize,
    },
    /// The time budget is too small for any answer: shipping needs at
    /// least 1 day, eating needs at least one hour per pile.
    NotEnoughTime {
        /// The smallest budget that could work.
        needed: u64,
        /// The budget that was given.
        available: u64,
    },
}

impl fmt::Display for AnswerSearchError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            AnswerSearchError::Empty => write!(f, "nothing to ship or eat"),
            AnswerSearchError::ZeroSize { index } => {
                write!(f, "the value at index {index} must be at least 1")
            }
            AnswerSearchError::NotEnoughTime { needed, available } => {
                write!(f, "needs at least {needed} time units, got {available}")
            }
        }
    }
}

impl std::error::Error for AnswerSearchError {}

/// Checks the shared preconditions: non-empty and every value at least 1.
fn check_sizes(values: &[u64]) -> Result<(), AnswerSearchError> {
    if values.is_empty() {
        return Err(AnswerSearchError::Empty);
    }
    match values.iter().position(|&v| v == 0) {
        Some(index) => Err(AnswerSearchError::ZeroSize { index }),
        None => Ok(()),
    }
}

/// Smallest value in `[lo, hi]` for which `feasible` is true, given that
/// `feasible` is false then true as the value grows and true at `hi`.
/// The heart of every "binary search on the answer". O(log(hi - lo))
/// calls to `feasible`.
fn first_feasible(mut lo: u64, mut hi: u64, feasible: impl Fn(u64) -> bool) -> u64 {
    // Invariant: the answer is in [lo, hi] (feasible(hi) is true).
    while lo < hi {
        let mid = lo + (hi - lo) / 2; // no overflow, unlike (lo + hi) / 2
        if feasible(mid) {
            hi = mid; // mid works; the answer is mid or smaller
        } else {
            lo = mid + 1; // mid fails, so does everything below it
        }
    }
    lo
}

/// Minimum ship capacity that delivers `weights` **in the given order**
/// within `days` days, where each day loads a contiguous run of packages
/// whose total is at most the capacity.
///
/// The answer lies in `[max(weights), sum(weights)]`: below the heaviest
/// package that package can never ship, and the total ships everything in
/// one day. "Can capacity `c` make it in `days`?" is monotonic (a bigger
/// ship never needs more days), so binary search finds the first `c` that
/// can. Feasibility is a greedy pass: start a new day when the next
/// package does not fit.
///
/// O(n log(sum)) time, O(1) extra space. The total saturates at
/// `u64::MAX` rather than overflowing.
///
/// # Errors
/// [`AnswerSearchError::Empty`] for no packages,
/// [`AnswerSearchError::ZeroSize`] for a weight of 0, and
/// [`AnswerSearchError::NotEnoughTime`] for `days == 0`.
///
/// ```
/// use dsa::algorithms::searching::binarysearchonanswer::ship_within_days;
/// assert_eq!(ship_within_days(&[1, 2, 3, 4, 5, 6, 7, 8, 9, 10], 5), Ok(15));
/// assert_eq!(ship_within_days(&[3, 2, 2, 4, 1, 4], 3), Ok(6));
/// assert!(ship_within_days(&[1, 2], 0).is_err());
/// ```
pub fn ship_within_days(weights: &[u64], days: u64) -> Result<u64, AnswerSearchError> {
    check_sizes(weights)?;
    if days == 0 {
        return Err(AnswerSearchError::NotEnoughTime {
            needed: 1,
            available: 0,
        });
    }
    let heaviest = weights.iter().copied().max().unwrap_or(1);
    let total = weights.iter().fold(0u64, |sum, &w| sum.saturating_add(w));
    Ok(first_feasible(heaviest, total, |capacity| {
        days_needed(weights, capacity) <= days
    }))
}

/// Days the greedy loader needs with `capacity` (every weight must be at
/// most `capacity`). O(n).
fn days_needed(weights: &[u64], capacity: u64) -> u64 {
    let (mut days, mut load) = (1u64, 0u64);
    for &w in weights {
        // `w > capacity - load` is `load + w > capacity` without overflow.
        if w > capacity - load {
            days += 1;
            load = 0;
        }
        load += w;
    }
    days
}

/// Minimum integer eating speed `k >= 1` (bananas per hour) that finishes
/// every pile within `h` hours, eating from one pile per hour
/// (`ceil(pile / k)` hours per pile).
///
/// The answer lies in `[1, max(piles)]`: at the largest pile's size every
/// pile takes exactly one hour. Hours needed only fall as `k` grows, so
/// binary search finds the first `k` that fits in `h`. The ceiling is
/// computed with integers (`p / k`, plus one if there is a remainder):
/// a floating-point `ceil(p as f64 / k as f64)` is wrong for huge piles.
///
/// O(n log(max pile)) time, O(1) extra space.
///
/// # Errors
/// [`AnswerSearchError::Empty`] for no piles,
/// [`AnswerSearchError::ZeroSize`] for a pile of 0, and
/// [`AnswerSearchError::NotEnoughTime`] when `h < piles.len()` (each pile
/// needs at least one hour, so no speed is enough).
///
/// ```
/// use dsa::algorithms::searching::binarysearchonanswer::min_eating_speed;
/// assert_eq!(min_eating_speed(&[3, 6, 7, 11], 8), Ok(4));
/// assert_eq!(min_eating_speed(&[1_000_000_000], 2), Ok(500_000_000));
/// assert!(min_eating_speed(&[3, 3], 1).is_err());
/// ```
pub fn min_eating_speed(piles: &[u64], h: u64) -> Result<u64, AnswerSearchError> {
    check_sizes(piles)?;
    let needed = piles.len() as u64;
    if h < needed {
        return Err(AnswerSearchError::NotEnoughTime {
            needed,
            available: h,
        });
    }
    let largest = piles.iter().copied().max().unwrap_or(1);
    Ok(first_feasible(1, largest, |speed| {
        hours_needed(piles, speed) <= h
    }))
}

/// Hours to eat every pile at `speed` (> 0). O(n); saturates instead of
/// overflowing.
fn hours_needed(piles: &[u64], speed: u64) -> u64 {
    piles.iter().fold(0u64, |hours, &p| {
        let ceil = p / speed + u64::from(p % speed != 0);
        hours.saturating_add(ceil)
    })
}

/// Largest `r` with `r * r <= n`: binary search on the *answer* instead of
/// on an array. The predicate `r * r <= n` is true then false as `r` grows,
/// which is all binary search needs. O(log n) (32 steps for a `u64`).
///
/// ```
/// use dsa::algorithms::searching::binarysearchonanswer::integer_sqrt;
/// assert_eq!(integer_sqrt(15), 3);
/// assert_eq!(integer_sqrt(16), 4);
/// assert_eq!(integer_sqrt(u64::MAX), 4_294_967_295);
/// ```
pub fn integer_sqrt(n: u64) -> u64 {
    // Search r in [0, 2^32): the square root of any u64 is below 2^32.
    let (mut lo, mut hi): (u64, u64) = (0, 1 << 32);
    // Invariant: lo*lo <= n and hi*hi > n, so the answer is in [lo, hi).
    while hi - lo > 1 {
        let mid = lo + (hi - lo) / 2;
        // Compare in u128 so mid * mid cannot overflow.
        match (u128::from(mid) * u128::from(mid)).cmp(&u128::from(n)) {
            Ordering::Greater => hi = mid,
            _ => lo = mid,
        }
    }
    lo
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn integer_sqrt_matches_definition() {
        for n in 0..2_000u64 {
            let r = integer_sqrt(n);
            assert!(r * r <= n && (r + 1) * (r + 1) > n, "n = {n}");
        }
    }

    #[test]
    fn integer_sqrt_extremes() {
        assert_eq!(integer_sqrt(0), 0);
        assert_eq!(integer_sqrt(1), 1);
        assert_eq!(integer_sqrt(u64::MAX), u64::from(u32::MAX));
        let big = u64::from(u32::MAX) * u64::from(u32::MAX);
        assert_eq!(integer_sqrt(big), u64::from(u32::MAX));
        assert_eq!(integer_sqrt(big - 1), u64::from(u32::MAX) - 1);
    }

    /// Brute force for ship_within_days: try every capacity upwards.
    fn ship_brute(weights: &[u64], days: u64) -> u64 {
        let heaviest = *weights.iter().max().unwrap();
        (heaviest..)
            .find(|&c| days_needed(weights, c) <= days)
            .unwrap()
    }

    #[test]
    fn ship_matches_brute_force() {
        let weights = [3, 1, 4, 1, 5, 9, 2, 6, 5, 3];
        for days in 1..=12 {
            assert_eq!(
                ship_within_days(&weights, days),
                Ok(ship_brute(&weights, days)),
                "days = {days}"
            );
        }
    }

    #[test]
    fn ship_capacity_is_at_least_the_heaviest_package() {
        // Bug guarded: searching from 1 returns a capacity that cannot lift
        // the single package.
        assert_eq!(ship_within_days(&[10], 1), Ok(10));
        assert_eq!(ship_within_days(&[5, 5, 5], 3), Ok(5));
        assert_eq!(ship_within_days(&[1, 2, 3], 10), Ok(3));
    }

    #[test]
    fn ship_errors() {
        assert_eq!(ship_within_days(&[], 1), Err(AnswerSearchError::Empty));
        assert_eq!(
            ship_within_days(&[1, 0], 1),
            Err(AnswerSearchError::ZeroSize { index: 1 })
        );
        assert_eq!(
            ship_within_days(&[1, 2], 0),
            Err(AnswerSearchError::NotEnoughTime {
                needed: 1,
                available: 0
            })
        );
    }

    #[test]
    fn ship_with_huge_weights_does_not_overflow() {
        let big = u64::MAX / 2;
        assert_eq!(ship_within_days(&[big, big], 2), Ok(big));
        assert_eq!(ship_within_days(&[big, big, 1], 3), Ok(big));
    }

    #[test]
    fn koko_matches_brute_force() {
        let piles = [30, 11, 23, 4, 20];
        for h in 5..=40 {
            let brute = (1..).find(|&k| hours_needed(&piles, k) <= h).unwrap();
            assert_eq!(min_eating_speed(&piles, h), Ok(brute), "h = {h}");
        }
    }

    #[test]
    fn koko_huge_pile_uses_integer_ceiling() {
        assert_eq!(min_eating_speed(&[1_000_000_000], 2), Ok(500_000_000));
        assert_eq!(min_eating_speed(&[u64::MAX], 1), Ok(u64::MAX));
        assert_eq!(min_eating_speed(&[5, 5], 10), Ok(1));
    }

    #[test]
    fn koko_errors() {
        assert_eq!(min_eating_speed(&[], 3), Err(AnswerSearchError::Empty));
        assert_eq!(
            min_eating_speed(&[0], 1),
            Err(AnswerSearchError::ZeroSize { index: 0 })
        );
        assert_eq!(
            min_eating_speed(&[3, 3], 1),
            Err(AnswerSearchError::NotEnoughTime {
                needed: 2,
                available: 1
            })
        );
        assert!(AnswerSearchError::Empty.to_string().contains("nothing"));
    }
}
