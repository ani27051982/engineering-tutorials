//! # Dynamic programming
//!
//! Dynamic programming (DP) solves a problem by combining answers to
//! smaller, **overlapping** subproblems and storing each answer so it is
//! computed once. Two styles:
//!
//! * **Top-down (memoisation)**: write the natural recursion, cache results.
//!   See [`fibonacci_memo`].
//! * **Bottom-up (tabulation)**: fill a table from the smallest subproblem
//!   upwards; no recursion. See [`fibonacci_bottom_up`] and every other
//!   function here.
//!
//! | Function | Time | Space |
//! |---|---|---|
//! | [`fibonacci_memo`] | O(n) | O(n) (memo + recursion) |
//! | [`fibonacci_bottom_up`] | O(n) | O(1) |
//! | [`coin_change`] | O(amount × coins) | O(amount) |
//! | [`lcs`] | O(len(a) × len(b)) | O(len(a) × len(b)) |
//! | [`knapsack`] | O(items × capacity) | O(capacity) |

use crate::DsaError;

/// Largest `n` whose Fibonacci number fits in a `u64` (fib(93) ≈ 1.2e19).
pub const MAX_FIBONACCI_N: u32 = 93;

/// n-th Fibonacci number (fib(0) = 0, fib(1) = 1), top-down with a memo.
///
/// The plain recursion `fib(n-1) + fib(n-2)` is O(φⁿ) because it solves the
/// same subproblems again and again; caching each answer makes it O(n).
/// Returns `None` when the result would not fit in a `u64` (n > 93).
///
/// ```
/// use dsa::algorithms::dynamicprogramming::fibonacci_memo;
/// assert_eq!(fibonacci_memo(70), Some(190_392_490_709_135));
/// assert_eq!(fibonacci_memo(94), None);
/// ```
pub fn fibonacci_memo(n: u32) -> Option<u64> {
    if n > MAX_FIBONACCI_N {
        // Also bounds the recursion depth to 93 frames.
        return None;
    }
    let mut memo: Vec<Option<u64>> = vec![None; n as usize + 1];
    Some(fib_memo(n as usize, &mut memo))
}

fn fib_memo(n: usize, memo: &mut [Option<u64>]) -> u64 {
    if n < 2 {
        return n as u64;
    }
    if let Some(known) = memo[n] {
        return known;
    }
    // Cannot overflow: the caller guarantees n <= MAX_FIBONACCI_N.
    let value = fib_memo(n - 1, memo) + fib_memo(n - 2, memo);
    memo[n] = Some(value);
    value
}

/// n-th Fibonacci number, bottom-up keeping only the last two values.
///
/// Each step needs only fib(i-1) and fib(i-2), so the whole table collapses
/// to two variables: O(n) time, O(1) space. `checked_add` turns overflow
/// into `None` instead of a panic or a wrapped wrong answer.
///
/// ```
/// use dsa::algorithms::dynamicprogramming::fibonacci_bottom_up;
/// assert_eq!(fibonacci_bottom_up(10), Some(55));
/// assert_eq!(fibonacci_bottom_up(93), Some(12_200_160_415_121_876_738));
/// assert_eq!(fibonacci_bottom_up(94), None);
/// ```
pub fn fibonacci_bottom_up(n: u32) -> Option<u64> {
    if n == 0 {
        return Some(0);
    }
    let (mut previous, mut current) = (0u64, 1u64);
    // Stop at fib(n) itself; computing one step further would overflow at n = 93.
    for _ in 1..n {
        let next = previous.checked_add(current)?;
        previous = current;
        current = next;
    }
    Some(current)
}

/// The n-th Fibonacci number. Same as [`fibonacci_bottom_up`].
pub fn fibonacci(n: u32) -> Option<u64> {
    fibonacci_bottom_up(n)
}

/// Fewest coins (unlimited supply of each denomination) that add up to
/// `amount`, or `None` if it cannot be made. The fixtures write `None` as -1.
///
/// `best[x]` = min over coins `c <= x` of `best[x - c] + 1`, with
/// `best[0] = 0`. Greedy (largest coin first) is wrong in general: for coins
/// `[1, 3, 4]` and amount 6 greedy gives 4+1+1, DP finds 3+3.
/// O(amount × coins) time, O(amount) space.
///
/// ```
/// use dsa::algorithms::dynamicprogramming::coin_change;
/// assert_eq!(coin_change(&[1, 3, 4], 6), Some(2));
/// assert_eq!(coin_change(&[2], 3), None);
/// ```
pub fn coin_change(coins: &[usize], amount: usize) -> Option<usize> {
    // `None` in the table means "not reachable yet".
    let mut best: Vec<Option<usize>> = vec![None; amount + 1];
    best[0] = Some(0);
    for x in 1..=amount {
        best[x] = coins
            .iter()
            .filter(|&&c| c > 0 && c <= x)
            .filter_map(|&c| best[x - c])
            .min()
            .map(|fewest| fewest + 1);
    }
    best[amount]
}

/// Length of the longest common subsequence of `a` and `b` (characters in
/// the same order, not necessarily adjacent). Compares Unicode `char`s.
///
/// `table[i][j]` is the LCS length of the first `i` chars of `a` and the
/// first `j` chars of `b`: on a match extend the diagonal, otherwise take
/// the better of dropping one char from either string.
/// O(len(a) × len(b)) time and space (two rows would suffice for the length).
///
/// ```
/// use dsa::algorithms::dynamicprogramming::lcs;
/// assert_eq!(lcs("AGGTAB", "GXTXAYB"), 4); // "GTAB"
/// ```
pub fn lcs(a: &str, b: &str) -> usize {
    let a: Vec<char> = a.chars().collect();
    let b: Vec<char> = b.chars().collect();
    let mut table = vec![vec![0usize; b.len() + 1]; a.len() + 1];
    for i in 1..=a.len() {
        for j in 1..=b.len() {
            table[i][j] = if a[i - 1] == b[j - 1] {
                table[i - 1][j - 1] + 1
            } else {
                table[i - 1][j].max(table[i][j - 1])
            };
        }
    }
    table[a.len()][b.len()]
}

/// 0/1 knapsack: the largest total value of items whose weights fit in
/// `capacity`, each item used at most once.
///
/// One row `best[c]` = best value with capacity `c` using the items seen so
/// far. Capacities are updated from high to low so that each item is
/// counted at most once (low to high would allow reusing it: that is the
/// *unbounded* knapsack). O(items × capacity) time, O(capacity) space.
///
/// # Errors
/// [`DsaError::LengthMismatch`] if `weights` and `values` differ in length.
///
/// ```
/// use dsa::algorithms::dynamicprogramming::knapsack;
/// assert_eq!(knapsack(&[1, 3, 4, 5], &[1, 4, 5, 7], 7), Ok(9));
/// ```
pub fn knapsack(weights: &[usize], values: &[u64], capacity: usize) -> Result<u64, DsaError> {
    if weights.len() != values.len() {
        return Err(DsaError::LengthMismatch {
            left: weights.len(),
            right: values.len(),
        });
    }
    let mut best = vec![0u64; capacity + 1];
    for (&weight, &value) in weights.iter().zip(values) {
        for c in (weight..=capacity).rev() {
            best[c] = best[c].max(best[c - weight] + value);
        }
    }
    Ok(best[capacity])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn both_fibonacci_styles_agree_up_to_the_u64_limit() {
        for n in 0..=MAX_FIBONACCI_N {
            assert_eq!(fibonacci_memo(n), fibonacci_bottom_up(n), "n = {n}");
        }
        assert_eq!(fibonacci(0), Some(0));
        assert_eq!(fibonacci(1), Some(1));
        assert_eq!(fibonacci(50), Some(12_586_269_025));
        assert_eq!(fibonacci_memo(MAX_FIBONACCI_N + 1), None);
        assert_eq!(fibonacci_bottom_up(MAX_FIBONACCI_N + 1), None);
    }

    #[test]
    fn coin_change_cases() {
        assert_eq!(coin_change(&[1, 2, 5], 11), Some(3));
        assert_eq!(coin_change(&[1], 0), Some(0));
        assert_eq!(coin_change(&[5, 10], 1), None);
        assert_eq!(coin_change(&[], 0), Some(0));
        assert_eq!(coin_change(&[0, 2], 4), Some(2), "zero coins are ignored");
    }

    #[test]
    fn lcs_cases() {
        assert_eq!(lcs("abcde", "ace"), 3);
        assert_eq!(lcs("abc", "def"), 0);
        assert_eq!(lcs("", "abc"), 0);
        assert_eq!(lcs("same", "same"), 4);
        assert_eq!(lcs("héllo", "hello"), 4, "compares chars, not bytes");
    }

    #[test]
    fn knapsack_cases() {
        assert_eq!(knapsack(&[10, 20, 30], &[60, 100, 120], 50), Ok(220));
        assert_eq!(knapsack(&[5], &[10], 4), Ok(0));
        assert_eq!(knapsack(&[], &[], 10), Ok(0));
        assert_eq!(knapsack(&[2, 2, 2], &[3, 3, 3], 6), Ok(9));
        assert_eq!(
            knapsack(&[1, 2], &[1], 5),
            Err(DsaError::LengthMismatch { left: 2, right: 1 })
        );
    }

    #[test]
    fn knapsack_uses_each_item_once() {
        // Unbounded knapsack would take the single item three times (value 30).
        assert_eq!(knapsack(&[1], &[10], 3), Ok(10));
    }
}
