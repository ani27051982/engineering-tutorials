//! # Jump search
//!
//! On sorted input, jump ahead in blocks of `√n` until the block's last
//! element is no longer smaller than the target, then scan that one block
//! from the left. O(√n) comparisons, O(1) extra space. Returns the
//! **leftmost** match, like [`binary_search`](crate::algorithms::searching::binarysearch::binary_search).
//!
//! Author: Animesh Kumar Dubey

use crate::algorithms::searching::binarysearchonanswer::integer_sqrt;

/// Leftmost index of `target` in the ascending slice `items`, or `None`
/// (the fixtures write that as `-1`).
///
/// 1. `step = ⌊√n⌋` (an integer square root, no floating point; at least 1).
/// 2. Jump block by block while the block's **last** element is smaller
///    than the target: the target cannot be inside such a block.
/// 3. Scan the block left to right; stop at the first element equal to the
///    target (leftmost, because no earlier block holds it) or at the first
///    larger one (not present).
///
/// Testing the block's last element (not its first) is what makes the
/// answer leftmost: a run of duplicates that starts in one block and
/// continues into the next is entered at its first copy.
///
/// O(√n) comparisons: at most `n / step` jumps plus one block of `step`.
/// O(1) extra space. Useful when jumping back is expensive (tape, linked
/// blocks); on an array binary search is faster.
///
/// ```
/// use dsa::algorithms::searching::jumpsearch::jump_search;
/// let items = [0, 1, 2, 3, 3, 3, 3, 3, 3, 4, 5, 6, 7, 8, 9, 10];
/// assert_eq!(jump_search(&items, &3), Some(3));
/// assert_eq!(jump_search(&items, &11), None);
/// ```
pub fn jump_search<T: Ord>(items: &[T], target: &T) -> Option<usize> {
    let n = items.len();
    // integer_sqrt(n) <= n, so the cast back to usize is lossless.
    let step = (integer_sqrt(n as u64) as usize).max(1);
    let (mut prev, mut end) = (0, step);
    while end < n && items[end - 1] < *target {
        prev = end;
        end += step;
    }
    for (i, item) in items.iter().enumerate().take(end.min(n)).skip(prev) {
        if item == target {
            return Some(i);
        }
        if item > target {
            return None; // Sorted: the target would have been before this.
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_every_element_of_a_distinct_list() {
        let items: Vec<i32> = (0..50).map(|x| x * 2).collect();
        for (i, x) in items.iter().enumerate() {
            assert_eq!(jump_search(&items, x), Some(i));
            assert_eq!(jump_search(&items, &(x + 1)), None);
        }
    }

    #[test]
    fn returns_the_leftmost_duplicate() {
        // Bug guarded: comparing the block's first element jumps past the
        // start of the run of 5s.
        let mut items = vec![1];
        items.extend(std::iter::repeat_n(5, 30));
        items.push(9);
        assert_eq!(jump_search(&items, &5), Some(1));
    }

    #[test]
    fn empty_single_and_out_of_range() {
        assert_eq!(jump_search::<i32>(&[], &1), None);
        assert_eq!(jump_search(&[4], &4), Some(0));
        assert_eq!(jump_search(&[4], &5), None);
        assert_eq!(jump_search(&[1, 3, 5], &-10), None);
        assert_eq!(jump_search(&[1, 3, 5], &10), None);
    }
}
