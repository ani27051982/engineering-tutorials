//! # Container with most water
//!
//! Given wall heights, pick two walls that, with the x-axis, hold the most
//! water: maximise `(j - i) * min(h[i], h[j])`. Start wide and always move
//! the shorter wall inward. O(n) time, O(1) space.
//!
//! Author: Animesh Kumar Dubey

/// The largest `(j - i) * min(heights[i], heights[j])` over `i < j`, or 0
/// with fewer than two walls.
///
/// Start with the widest container. Moving the taller wall inward can only
/// shrink the width without raising the limiting (shorter) wall, so the only
/// move that might help is moving the shorter wall. O(n).
///
/// ```
/// use dsa::algorithms::twopointers::containerwithmostwater::max_area;
/// assert_eq!(max_area(&[1, 8, 6, 2, 5, 4, 8, 3, 7]), 49);
/// ```
pub fn max_area(heights: &[u64]) -> u64 {
    if heights.len() < 2 {
        return 0;
    }
    let (mut i, mut j, mut best) = (0, heights.len() - 1, 0);
    while i < j {
        let width = (j - i) as u64;
        best = best.max(width * heights[i].min(heights[j]));
        if heights[i] < heights[j] {
            i += 1;
        } else {
            j -= 1;
        }
    }
    best
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classic_cases() {
        assert_eq!(max_area(&[1, 1]), 1);
        assert_eq!(max_area(&[4, 3, 2, 1, 4]), 16);
        assert_eq!(max_area(&[1, 2, 1]), 2);
    }

    #[test]
    fn fewer_than_two_walls_hold_nothing() {
        assert_eq!(max_area(&[2]), 0);
        assert_eq!(max_area(&[]), 0);
    }

    #[test]
    fn matches_brute_force_on_small_inputs() {
        let heights = [3, 9, 3, 4, 7, 2, 12, 6];
        let brute = (0..heights.len())
            .flat_map(|i| (i + 1..heights.len()).map(move |j| (i, j)))
            .map(|(i, j)| (j - i) as u64 * heights[i].min(heights[j]))
            .max()
            .unwrap();
        assert_eq!(max_area(&heights), brute);
    }
}
