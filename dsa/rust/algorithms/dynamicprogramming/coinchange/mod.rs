//! # Coin change (fewest coins)
//!
//! Given coin denominations (unlimited supply of each) and an amount, find
//! the fewest coins that add up to the amount. Bottom-up DP over amounts
//! `0..=amount`: O(amount × coins) time, O(amount) space.
//!
//! Author: Animesh Kumar Dubey

/// Fewest coins (unlimited supply of each denomination) that add up to
/// `amount`, or `None` if it cannot be made. The fixtures write `None` as -1.
///
/// `best[x]` = min over coins `c <= x` of `best[x - c] + 1`, with
/// `best[0] = 0`. Greedy (largest coin first) is wrong in general: for coins
/// `[1, 3, 4]` and amount 6 greedy gives 4+1+1, DP finds 3+3. Zero-valued
/// coins are ignored (they would never reduce the amount).
/// O(amount × coins) time, O(amount) space.
///
/// ```
/// use dsa::algorithms::dynamicprogramming::coinchange::coin_change;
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classic_cases() {
        assert_eq!(coin_change(&[1, 2, 5], 11), Some(3));
        assert_eq!(coin_change(&[1, 3, 4], 6), Some(2), "greedy would say 3");
    }

    #[test]
    fn edge_cases() {
        assert_eq!(coin_change(&[1], 0), Some(0));
        assert_eq!(coin_change(&[5, 10], 1), None);
        assert_eq!(coin_change(&[], 0), Some(0));
        assert_eq!(coin_change(&[], 3), None);
        assert_eq!(coin_change(&[0, 2], 4), Some(2), "zero coins are ignored");
    }
}
