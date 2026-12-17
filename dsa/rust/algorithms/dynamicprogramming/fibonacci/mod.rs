//! # Fibonacci numbers, two ways
//!
//! `fib(0) = 0`, `fib(1) = 1`, `fib(n) = fib(n-1) + fib(n-2)`. The naive
//! recursion is O(φⁿ) because it solves the same subproblems over and over;
//! it is the classic first example of dynamic programming:
//!
//! * [`fibonacci_memo`]: top-down, the recursion plus a cache. O(n).
//! * [`fibonacci_bottom_up`]: tabulation collapsed to two variables. O(n)
//!   time, O(1) space.
//!
//! Author: Animesh Kumar Dubey

/// Largest `n` whose Fibonacci number fits in a `u64` (fib(93) ≈ 1.2e19).
pub const MAX_FIBONACCI_N: u32 = 93;

/// n-th Fibonacci number (fib(0) = 0, fib(1) = 1), top-down with a memo.
///
/// The plain recursion `fib(n-1) + fib(n-2)` is O(φⁿ) because it solves the
/// same subproblems again and again; caching each answer makes it O(n).
/// Returns `None` when the result would not fit in a `u64` (n > 93).
///
/// ```
/// use dsa::algorithms::dynamicprogramming::fibonacci::fibonacci_memo;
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
/// use dsa::algorithms::dynamicprogramming::fibonacci::fibonacci_bottom_up;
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
///
/// ```
/// use dsa::algorithms::dynamicprogramming::fibonacci::fibonacci;
/// assert_eq!(fibonacci(70), Some(190_392_490_709_135));
/// ```
pub fn fibonacci(n: u32) -> Option<u64> {
    fibonacci_bottom_up(n)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn both_styles_agree_up_to_the_u64_limit() {
        for n in 0..=MAX_FIBONACCI_N {
            assert_eq!(fibonacci_memo(n), fibonacci_bottom_up(n), "n = {n}");
        }
    }

    #[test]
    fn known_values() {
        assert_eq!(fibonacci(0), Some(0));
        assert_eq!(fibonacci(1), Some(1));
        assert_eq!(fibonacci(2), Some(1));
        assert_eq!(fibonacci(50), Some(12_586_269_025));
    }

    #[test]
    fn past_the_limit_is_none() {
        assert_eq!(fibonacci_memo(MAX_FIBONACCI_N + 1), None);
        assert_eq!(fibonacci_bottom_up(MAX_FIBONACCI_N + 1), None);
        assert_eq!(fibonacci(u32::MAX), None);
    }
}
