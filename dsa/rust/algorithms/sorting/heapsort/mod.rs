//! # Heap sort
//!
//! Build a max-heap inside the array, then repeatedly swap the maximum to
//! the end and restore the heap on the shrinking prefix. O(n log n) in every
//! case, O(1) extra space, not stable.
//!
//! Author: Animesh Kumar Dubey

/// Heap sort: returns a new sorted `Vec`; the input is not modified.
///
/// O(n log n) in every case with O(1) extra space (beyond the output copy).
/// Not stable.
///
/// ```
/// use dsa::algorithms::sorting::heapsort::heap_sort;
/// assert_eq!(heap_sort(&[4, 4, 1, 9]), vec![1, 4, 4, 9]);
/// ```
pub fn heap_sort<T: Ord + Clone>(input: &[T]) -> Vec<T> {
    let mut items = input.to_vec();
    let n = items.len();
    // Heapify bottom-up: leaves are already heaps, so start at the last parent.
    for root in (0..n / 2).rev() {
        sift_down(&mut items, root, n);
    }
    for end in (1..n).rev() {
        // items[0] is the max of items[..=end]; park it in its final slot.
        items.swap(0, end);
        sift_down(&mut items, 0, end);
    }
    items
}

/// Moves `items[root]` down until both children are smaller, looking only
/// at `items[..len]`. O(log len).
fn sift_down<T: Ord>(items: &mut [T], mut root: usize, len: usize) {
    loop {
        let left = 2 * root + 1;
        if left >= len {
            return;
        }
        let right = left + 1;
        let larger = if right < len && items[right] > items[left] {
            right
        } else {
            left
        };
        if items[root] >= items[larger] {
            return;
        }
        items.swap(root, larger);
        root = larger;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::algorithms::sorting::testsupport::check_sorts_i64;

    #[test]
    fn sorts_edge_cases_without_mutating_input() {
        check_sorts_i64("heap_sort", heap_sort);
    }

    #[test]
    fn sift_down_restores_the_heap_property() {
        // Root 1 is out of place; children 9 and 8 are heaps.
        let mut items = [1, 9, 8, 4, 5];
        let len = items.len();
        sift_down(&mut items, 0, len);
        assert_eq!(items[0], 9);
        for i in 0..items.len() {
            for child in [2 * i + 1, 2 * i + 2] {
                if child < items.len() {
                    assert!(items[i] >= items[child], "{items:?}");
                }
            }
        }
    }

    #[test]
    fn sorts_strings() {
        assert_eq!(heap_sort(&["b", "c", "a"]), vec!["a", "b", "c"]);
    }
}
