//! # Two pointers
//!
//! Keep two indices into a sequence and move them toward each other (or in
//! the same direction) based on what you see. Each step discards at least
//! one candidate for good, so problems that look O(n²) (try every pair)
//! become O(n). The trick needs some structure, usually sorted input or a
//! symmetry such as a palindrome.
//!
//! | Function | Time | Extra space |
//! |---|---|---|
//! | [`pair_sum`] | O(n) | O(1) |
//! | [`remove_duplicates`] | O(n) | O(n) for the new `Vec` |
//! | [`is_palindrome`] | O(n) | O(n) for the filtered bytes |
//! | [`max_area`] | O(n) | O(1) |

/// Indices `(i, j)` with `i < j` and `sorted[i] + sorted[j] == target`, or
/// `None`. `sorted` must be ascending.
///
/// Start at both ends. If the sum is too small, only moving `i` right can
/// increase it; if too large, only moving `j` left can decrease it. So every
/// step safely rules out one index. O(n).
///
/// ```
/// use dsa::algorithms::twopointers::pair_sum;
/// assert_eq!(pair_sum(&[1, 2, 4, 7, 11, 15], 15), Some((2, 4)));
/// assert_eq!(pair_sum(&[1, 2, 3], 7), None);
/// ```
pub fn pair_sum(sorted: &[i64], target: i64) -> Option<(usize, usize)> {
    if sorted.is_empty() {
        return None;
    }
    let (mut i, mut j) = (0, sorted.len() - 1);
    while i < j {
        // Widen to i128 so two large i64 values cannot overflow.
        let sum = i128::from(sorted[i]) + i128::from(sorted[j]);
        let target = i128::from(target);
        if sum == target {
            return Some((i, j));
        }
        if sum < target {
            i += 1;
        } else {
            j -= 1;
        }
    }
    None
}

/// A new `Vec` with consecutive duplicates collapsed: for sorted input that
/// means each distinct value once, in order. The input is not modified.
///
/// A "write" pointer trails a "read" pointer; a value is kept only when it
/// differs from the last value kept. O(n).
///
/// ```
/// use dsa::algorithms::twopointers::remove_duplicates;
/// assert_eq!(remove_duplicates(&[0, 0, 1, 1, 1, 2]), vec![0, 1, 2]);
/// ```
pub fn remove_duplicates<T: PartialEq + Clone>(sorted: &[T]) -> Vec<T> {
    let mut out: Vec<T> = Vec::with_capacity(sorted.len());
    for item in sorted {
        if out.last() != Some(item) {
            out.push(item.clone());
        }
    }
    out
}

/// `true` if `text` reads the same both ways, considering only ASCII letters
/// and digits and ignoring case. Every other character (spaces, punctuation,
/// non-ASCII) is skipped. The empty string is a palindrome.
///
/// ```
/// use dsa::algorithms::twopointers::is_palindrome;
/// assert!(is_palindrome("A man, a plan, a canal: Panama"));
/// assert!(!is_palindrome("race a car"));
/// ```
pub fn is_palindrome(text: &str) -> bool {
    // Bytes are safe here: every kept character is ASCII, a single byte.
    let kept: Vec<u8> = text
        .bytes()
        .filter(u8::is_ascii_alphanumeric)
        .map(|b| b.to_ascii_lowercase())
        .collect();
    if kept.is_empty() {
        return true;
    }
    let (mut left, mut right) = (0, kept.len() - 1);
    while left < right {
        if kept[left] != kept[right] {
            return false;
        }
        left += 1;
        right -= 1;
    }
    true
}

/// "Container with most water": the largest `(j - i) * min(h[i], h[j])`.
///
/// Start with the widest container. Moving the taller wall inward can only
/// shrink the width without raising the limiting (shorter) wall, so the only
/// move that might help is moving the shorter wall. O(n).
///
/// ```
/// use dsa::algorithms::twopointers::max_area;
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
    fn pair_sum_cases() {
        assert_eq!(pair_sum(&[], 0), None);
        assert_eq!(
            pair_sum(&[5], 10),
            None,
            "one element cannot pair with itself"
        );
        assert_eq!(pair_sum(&[-3, -1, 0, 2, 5], -1), Some((0, 3)));
        assert_eq!(pair_sum(&[2, 2, 3, 3], 6), Some((2, 3)));
        assert_eq!(pair_sum(&[i64::MAX - 1, i64::MAX], -1), None, "no overflow");
    }

    #[test]
    fn remove_duplicates_cases() {
        assert_eq!(remove_duplicates::<i32>(&[]), Vec::<i32>::new());
        assert_eq!(remove_duplicates(&[5]), vec![5]);
        assert_eq!(remove_duplicates(&[-1, -1, -1]), vec![-1]);
        let input = vec![1, 1, 2];
        let _ = remove_duplicates(&input);
        assert_eq!(input, vec![1, 1, 2], "input untouched");
    }

    #[test]
    fn palindrome_cases() {
        assert!(is_palindrome(""));
        assert!(is_palindrome(" "));
        assert!(is_palindrome("No 'x' in Nixon"));
        assert!(!is_palindrome("ab"));
        assert!(is_palindrome("été"), "non-ASCII letters are ignored");
    }

    #[test]
    fn max_area_cases() {
        assert_eq!(max_area(&[1, 1]), 1);
        assert_eq!(max_area(&[4, 3, 2, 1, 4]), 16);
        assert_eq!(max_area(&[1, 2, 1]), 2);
        assert_eq!(max_area(&[2]), 0);
        assert_eq!(max_area(&[]), 0);
    }
}
