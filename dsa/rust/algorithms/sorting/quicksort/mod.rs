//! # Quick sort
//!
//! Pick a pivot, partition into `< pivot | == pivot | > pivot`, sort the two
//! outer parts. O(n log n) expected, O(log n) stack, not stable.
//!
//! Author: Animesh Kumar Dubey

use std::cmp::Ordering;

/// Quick sort with a median-of-three pivot and a three-way partition.
/// Returns a new sorted `Vec`; the input is not modified.
///
/// * **Median of three** (first, middle, last) means already sorted or
///   reverse sorted input splits evenly instead of degrading to O(n²).
/// * **Three-way partition** (`< pivot | == pivot | > pivot`) means many
///   equal keys finish in one pass instead of degrading to O(n²).
/// * **Recurse on the smaller side, loop on the larger** caps the recursion
///   depth at O(log n), so even 1,000,000 elements cannot overflow the stack.
///
/// O(n log n) expected time. Not stable.
///
/// ```
/// use dsa::algorithms::sorting::quicksort::quick_sort;
/// let sorted: Vec<i32> = (0..10_000).collect();
/// assert_eq!(quick_sort(&sorted), sorted); // no stack overflow
/// ```
pub fn quick_sort<T: Ord + Clone>(input: &[T]) -> Vec<T> {
    let mut items = input.to_vec();
    quick_sort_in_place(&mut items);
    items
}

fn quick_sort_in_place<T: Ord + Clone>(mut slice: &mut [T]) {
    while slice.len() > 1 {
        let pivot = median_of_three(slice);
        let (less_end, greater_start) = partition_three_way(slice, &pivot);
        // Take the slice out of `slice` so its halves can outlive this loop turn.
        let whole = std::mem::take(&mut slice);
        let (less, rest) = whole.split_at_mut(less_end);
        let greater = &mut rest[greater_start - less_end..];
        // Recurse into the smaller part; iterate on the larger one. Each
        // recursive call gets at most half the elements, so depth <= log2 n.
        if less.len() < greater.len() {
            quick_sort_in_place(less);
            slice = greater;
        } else {
            quick_sort_in_place(greater);
            slice = less;
        }
    }
}

/// Median of the first, middle and last elements (a clone, so the pivot
/// value stays valid while the slice is rearranged).
fn median_of_three<T: Ord + Clone>(slice: &[T]) -> T {
    let mut trio = [&slice[0], &slice[slice.len() / 2], &slice[slice.len() - 1]];
    trio.sort();
    trio[1].clone()
}

/// Dutch national flag partition. Returns `(lt, gt)` such that
/// `slice[..lt] < pivot`, `slice[lt..gt] == pivot`, `slice[gt..] > pivot`.
fn partition_three_way<T: Ord>(slice: &mut [T], pivot: &T) -> (usize, usize) {
    let (mut lt, mut i, mut gt) = (0, 0, slice.len());
    // Invariant: [0, lt) < pivot, [lt, i) == pivot, [i, gt) unknown, [gt, len) > pivot.
    while i < gt {
        match slice[i].cmp(pivot) {
            Ordering::Less => {
                slice.swap(lt, i);
                lt += 1;
                i += 1;
            }
            Ordering::Greater => {
                gt -= 1;
                slice.swap(i, gt);
                // Do not advance i: the element swapped in is still unknown.
            }
            Ordering::Equal => i += 1,
        }
    }
    (lt, gt)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::algorithms::sorting::testsupport::check_sorts_i64;

    #[test]
    fn sorts_edge_cases_without_mutating_input() {
        check_sorts_i64("quick_sort", quick_sort);
    }

    #[test]
    fn handles_adversarial_shapes() {
        let ascending: Vec<i64> = (0..5_000).collect();
        let descending: Vec<i64> = (0..5_000).rev().collect();
        let equal = vec![1_i64; 5_000];
        assert_eq!(quick_sort(&ascending), ascending);
        assert_eq!(quick_sort(&descending), ascending);
        assert_eq!(quick_sort(&equal), equal);
    }

    #[test]
    fn partition_splits_into_three_bands() {
        let mut items = [5, 1, 5, 9, 3, 5, 7];
        let (lt, gt) = partition_three_way(&mut items, &5);
        assert!(items[..lt].iter().all(|&x| x < 5));
        assert!(items[lt..gt].iter().all(|&x| x == 5));
        assert!(items[gt..].iter().all(|&x| x > 5));
        assert_eq!(gt - lt, 3);
    }

    #[test]
    fn sorts_strings() {
        let words = ["pear", "apple", "fig"];
        assert_eq!(quick_sort(&words), vec!["apple", "fig", "pear"]);
    }
}
