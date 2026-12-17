//! # Subsets (power set) by backtracking
//!
//! Every subset of a list: 2ⁿ of them. The backtracking tree has one node
//! per subset, so emitting at *every* node (not only at leaves) lists each
//! subset exactly once. O(n · 2ⁿ).
//!
//! Author: Animesh Kumar Dubey

/// All `2ⁿ` subsets of `items` in **backtracking pre-order**:
///
/// ```text
/// go(start): emit a copy of current
///            for i in start..n: push items[i]; go(i + 1); pop
/// ```
///
/// so `[1, 2, 3]` gives `[], [1], [1,2], [1,2,3], [1,3], [2], [2,3], [3]`.
/// Elements keep their input order inside each subset; equal values are
/// not merged; `[]` gives `[[]]`.
///
/// Two easy mistakes: emitting only at the leaves of an include/exclude tree
/// (same subsets, different order), and storing the live `current` vector
/// instead of a copy (every entry would end up equal). Compare with
/// `bitmask_subsets` in `algorithms::bitmanipulation::bitmasksubsets`,
/// which lists the same subsets by counting in binary.
///
/// O(n · 2ⁿ) time, O(n) extra space besides the output.
///
/// ```
/// use dsa::algorithms::backtracking::subsets::subsets;
/// assert_eq!(subsets(&[1, 2]), vec![vec![], vec![1], vec![1, 2], vec![2]]);
/// ```
pub fn subsets<T: Clone>(items: &[T]) -> Vec<Vec<T>> {
    let mut out = Vec::with_capacity(1usize.checked_shl(items.len() as u32).unwrap_or(0));
    let mut current = Vec::with_capacity(items.len());
    go(items, 0, &mut current, &mut out);
    out
}

/// Emits `current`, then every extension using items from `start` on.
/// Recursion depth is at most n.
fn go<T: Clone>(items: &[T], start: usize, current: &mut Vec<T>, out: &mut Vec<Vec<T>>) {
    out.push(current.clone());
    for i in start..items.len() {
        current.push(items[i].clone());
        go(items, i + 1, current, out);
        current.pop();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pre_order_of_three() {
        assert_eq!(
            subsets(&[1, 2, 3]),
            vec![
                vec![],
                vec![1],
                vec![1, 2],
                vec![1, 2, 3],
                vec![1, 3],
                vec![2],
                vec![2, 3],
                vec![3]
            ]
        );
    }

    #[test]
    fn empty_input_has_the_empty_subset() {
        assert_eq!(subsets::<i64>(&[]), vec![Vec::<i64>::new()]);
    }

    #[test]
    fn duplicates_are_kept() {
        assert_eq!(subsets(&[5, 5]), vec![vec![], vec![5], vec![5, 5], vec![5]]);
    }

    #[test]
    fn count_is_two_to_the_n() {
        assert_eq!(subsets(&[0u8; 10]).len(), 1024);
    }
}
