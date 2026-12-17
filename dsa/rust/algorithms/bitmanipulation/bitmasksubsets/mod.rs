//! # Subsets by bitmask
//!
//! The subsets of an n-element list correspond one to one with the n-bit
//! numbers `0 .. 2^n - 1`: bit `i` set means "item `i` is in". Counting
//! from 0 to `2^n - 1` therefore lists every subset, with no recursion.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// The most items [`bitmask_subsets`] accepts: 2^20 subsets (about a
/// million lists) is already plenty for a lesson.
pub const MAX_ITEMS: usize = 20;

/// More than [`MAX_ITEMS`] items: the output would have more than 2^20
/// subsets.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct TooManyItems {
    /// How many items were given.
    pub count: usize,
}

impl fmt::Display for TooManyItems {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(
            f,
            "{} items would give 2^{} subsets; the limit is {MAX_ITEMS} items",
            self.count, self.count
        )
    }
}

impl std::error::Error for TooManyItems {}

/// All `2ⁿ` subsets of `items`: for `mask = 0, 1, …, 2ⁿ - 1` (ascending),
/// the subset holding `items[i]` for every set bit `i` of `mask`, in index
/// order. `[1, 2, 3]` gives `[], [1], [2], [1,2], [3], [1,3], [2,3],
/// [1,2,3]`. Equal values are not merged.
///
/// Bit `i` (`mask >> i & 1`) selects `items[i]`; reading bit `n - 1 - i`
/// instead reverses which element each bit means. The loop runs **up to
/// and including** `2ⁿ - 1`, the full set. Compare with `subsets` in
/// `algorithms::backtracking::subsets`: the same subsets in pre-order.
///
/// O(n · 2ⁿ) time and output size.
///
/// # Errors
/// [`TooManyItems`] if `items.len() > 20`, checked before generating
/// anything.
///
/// ```
/// use dsa::algorithms::bitmanipulation::bitmasksubsets::bitmask_subsets;
/// assert_eq!(bitmask_subsets(&[1, 2]), Ok(vec![vec![], vec![1], vec![2], vec![1, 2]]));
/// ```
pub fn bitmask_subsets<T: Clone>(items: &[T]) -> Result<Vec<Vec<T>>, TooManyItems> {
    let n = items.len();
    if n > MAX_ITEMS {
        return Err(TooManyItems { count: n });
    }
    let count = 1u32 << n;
    Ok((0..count)
        .map(|mask| {
            (0..n)
                .filter(|&i| mask >> i & 1 == 1)
                .map(|i| items[i].clone())
                .collect()
        })
        .collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn binary_counting_order() {
        assert_eq!(
            bitmask_subsets(&[1, 2, 3]),
            Ok(vec![
                vec![],
                vec![1],
                vec![2],
                vec![1, 2],
                vec![3],
                vec![1, 3],
                vec![2, 3],
                vec![1, 2, 3]
            ])
        );
    }

    #[test]
    fn element_order_follows_the_input() {
        let subsets = bitmask_subsets(&[3, 1, 2]).unwrap();
        assert_eq!(subsets[3], vec![3, 1]);
        assert_eq!(subsets[7], vec![3, 1, 2]);
    }

    #[test]
    fn empty_and_duplicates() {
        assert_eq!(bitmask_subsets::<i64>(&[]), Ok(vec![vec![]]));
        assert_eq!(
            bitmask_subsets(&[2, 2]),
            Ok(vec![vec![], vec![2], vec![2], vec![2, 2]])
        );
    }

    #[test]
    fn size_limit() {
        assert_eq!(bitmask_subsets(&[(); 20]).map(|s| s.len()), Ok(1 << 20));
        assert_eq!(bitmask_subsets(&[(); 21]), Err(TooManyItems { count: 21 }));
        assert!(TooManyItems { count: 21 }
            .to_string()
            .contains("limit is 20"));
    }
}
