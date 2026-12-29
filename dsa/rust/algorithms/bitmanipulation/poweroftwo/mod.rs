//! # Power of two
//!
//! A positive integer is a power of two exactly when it has a single 1 bit,
//! and `n & (n - 1)` clears the lowest 1 bit, so the test is one AND: O(1).
//!
//! Author: Animesh Kumar Dubey

/// `true` if `n` is a power of two (1, 2, 4, 8, …).
///
/// `n > 0 && n & (n - 1) == 0`:
///
/// * `n & (n - 1)` removes the lowest set bit; the result is 0 only if
///   there was exactly one set bit… or none, so `n > 0` is needed too
///   (without it 0 would count as a power of two).
/// * `n > 0` is checked first, so negative numbers (including the most
///   negative one, whose `n - 1` would overflow) never reach the bit test.
/// * In C, Java and JavaScript, `n & (n - 1) == 0` parses as
///   `n & ((n - 1) == 0)`; Rust and Go give `&` a higher precedence than
///   `==`, but the parentheses below keep the code readable in every language.
///
/// O(1) time and space. (The standard library has `u64::is_power_of_two`.)
///
/// ```
/// use dsa::algorithms::bitmanipulation::poweroftwo::is_power_of_two;
/// assert!(is_power_of_two(1024));
/// assert!(!is_power_of_two(0));
/// assert!(!is_power_of_two(-8));
/// ```
pub fn is_power_of_two(n: i64) -> bool {
    n > 0 && (n & (n - 1)) == 0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn powers() {
        for k in 0..63 {
            assert!(is_power_of_two(1 << k), "2^{k}");
        }
    }

    #[test]
    fn non_powers() {
        for n in [0, 3, 6, 12, 1023, (1 << 31) - 1, i64::MAX] {
            assert!(!is_power_of_two(n), "{n}");
        }
    }

    #[test]
    fn negatives_are_never_powers() {
        for n in [-1, -2, -1024, -(1 << 31), i64::MIN] {
            assert!(!is_power_of_two(n), "{n}");
        }
    }
}
