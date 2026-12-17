//! # Closest pair of points
//!
//! The two closest points among n points in the plane. Checking all pairs
//! is O(n²); divide and conquer splits the points by x, solves both halves,
//! and only has to look at a narrow strip around the split line, where a
//! packing argument bounds the work. O(n log n).
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// Fewer than two points: there is no pair.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TooFewPoints {
    /// How many points were given.
    pub count: usize,
}

impl fmt::Display for TooFewPoints {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "need at least two points, got {}", self.count)
    }
}

impl std::error::Error for TooFewPoints {}

/// The **squared** Euclidean distance between the closest two `(x, y)`
/// points. Squared distances of integer points are exact integers (no
/// square root, no float); duplicate points give 0.
///
/// 1. Sort the points by x (then y).
/// 2. `solve(points)`: with 3 or fewer points, compare every pair. Otherwise
///    split at the middle index; `best` = the smaller answer of the halves.
/// 3. A closer pair must straddle the split line `x = mid_x`, so both points
///    lie in the **strip** `(x - mid_x)² < best`. Take the strip in y order
///    and compare each point only with the following ones while
///    `(dy)² < best`; geometry limits that to a handful (at most 7) per
///    point. Skipping the strip misses pairs that straddle the split.
///    The y order comes for free: every call returns its points merged by
///    y, exactly like merge sort.
///
/// Coordinates are `i64`; the arithmetic is done in `i128`, which is exact
/// while every |coordinate| is below 2⁶² (about 4.6·10¹⁸). Beyond that a
/// squared distance can exceed `i128::MAX` and saturates there instead of
/// panicking.
///
/// O(n log n) time (`T(n) = 2T(n/2) + O(n)`), O(n) extra space, recursion
/// depth ⌈log₂ n⌉.
///
/// # Errors
/// [`TooFewPoints`] when given fewer than 2 points.
///
/// ```
/// use dsa::algorithms::divideandconquer::closestpair::closest_pair;
/// assert_eq!(closest_pair(&[(0, 0), (3, 4), (10, 10)]), Ok(25));
/// ```
pub fn closest_pair(points: &[(i64, i64)]) -> Result<i128, TooFewPoints> {
    if points.len() < 2 {
        return Err(TooFewPoints {
            count: points.len(),
        });
    }
    let mut sorted: Vec<(i128, i128)> = points
        .iter()
        .map(|&(x, y)| (i128::from(x), i128::from(y)))
        .collect();
    sorted.sort_unstable();
    Ok(solve(&mut sorted))
}

/// Squared distance of two points (saturating, see [`closest_pair`]).
/// The differences of two `i64` values always fit in `i128`.
fn squared_distance(p: (i128, i128), q: (i128, i128)) -> i128 {
    (p.0 - q.0)
        .saturating_pow(2)
        .saturating_add((p.1 - q.1).saturating_pow(2))
}

/// Closest pair of `pts`, which must be sorted by x and hold at least 2
/// points. On return `pts` is sorted by **y** instead: each call merges its
/// two halves by y, as merge sort does, so the strip never needs its own
/// sort and the whole recursion stays O(n log n).
fn solve(pts: &mut [(i128, i128)]) -> i128 {
    if pts.len() <= 3 {
        let mut best = i128::MAX;
        for i in 0..pts.len() {
            for j in i + 1..pts.len() {
                best = best.min(squared_distance(pts[i], pts[j]));
            }
        }
        pts.sort_unstable_by_key(|p| p.1);
        return best;
    }
    let mid = pts.len() / 2;
    // Read the split line BEFORE the recursive calls reorder the halves.
    let mid_x = pts[mid].0;
    let (left, right) = pts.split_at_mut(mid);
    let mut best = solve(left).min(solve(right));
    merge_by_y(pts, mid);

    // Points close enough to the split line, already in y order.
    let strip: Vec<(i128, i128)> = pts
        .iter()
        .copied()
        .filter(|p| (p.0 - mid_x).saturating_pow(2) < best)
        .collect();
    for (i, &p) in strip.iter().enumerate() {
        for &q in &strip[i + 1..] {
            if (q.1 - p.1).saturating_pow(2) >= best {
                break; // every later point is even further away in y
            }
            best = best.min(squared_distance(p, q));
        }
    }
    best
}

/// Merges the y-sorted runs `pts[..mid]` and `pts[mid..]` into one y-sorted run.
fn merge_by_y(pts: &mut [(i128, i128)], mid: usize) {
    let mut merged = Vec::with_capacity(pts.len());
    let (mut i, mut j) = (0, mid);
    while i < mid || j < pts.len() {
        if j == pts.len() || (i < mid && pts[i].1 <= pts[j].1) {
            merged.push(pts[i]);
            i += 1;
        } else {
            merged.push(pts[j]);
            j += 1;
        }
    }
    pts.copy_from_slice(&merged);
}

#[cfg(test)]
mod tests {
    use super::*;

    fn brute_force(points: &[(i64, i64)]) -> i128 {
        let p: Vec<(i128, i128)> = points.iter().map(|&(x, y)| (x.into(), y.into())).collect();
        let mut best = i128::MAX;
        for i in 0..p.len() {
            for j in i + 1..p.len() {
                best = best.min(squared_distance(p[i], p[j]));
            }
        }
        best
    }

    #[test]
    fn two_points() {
        assert_eq!(closest_pair(&[(0, 0), (3, 4)]), Ok(25));
    }

    #[test]
    fn duplicates_give_zero() {
        assert_eq!(closest_pair(&[(1, 1), (5, 5), (1, 1)]), Ok(0));
    }

    #[test]
    fn pair_straddling_the_split_is_found() {
        // Halves are far apart internally; the closest pair is (3,0)-(4,0).
        let points = [(0, 0), (1, 10), (3, 0), (4, 0), (6, 10), (7, 0)];
        assert_eq!(closest_pair(&points), Ok(1));
    }

    #[test]
    fn same_x_column() {
        let points: Vec<(i64, i64)> = (0..20).map(|i| (5, i * i)).collect();
        assert_eq!(closest_pair(&points), Ok(1));
    }

    #[test]
    fn matches_brute_force_on_a_spread() {
        let points: Vec<(i64, i64)> = (0..60)
            .map(|i: i64| ((i * 37) % 101 - 50, (i * 53) % 97 - 48))
            .collect();
        assert_eq!(closest_pair(&points), Ok(brute_force(&points)));
    }

    #[test]
    fn large_coordinates_are_exact_and_extreme_ones_saturate() {
        let far = 1i64 << 61;
        assert_eq!(closest_pair(&[(-far, 0), (far, 0)]), Ok(1i128 << 124));
        let extreme = [(i64::MIN, i64::MIN), (i64::MAX, i64::MAX)];
        assert_eq!(closest_pair(&extreme), Ok(i128::MAX));
    }

    #[test]
    fn fewer_than_two_points_is_an_error() {
        assert_eq!(closest_pair(&[]), Err(TooFewPoints { count: 0 }));
        assert_eq!(closest_pair(&[(1, 2)]), Err(TooFewPoints { count: 1 }));
        assert_eq!(
            TooFewPoints { count: 1 }.to_string(),
            "need at least two points, got 1"
        );
    }
}
