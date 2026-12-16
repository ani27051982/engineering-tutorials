//! # Sorting
//!
//! Five classic sorts, each returning a **new** sorted `Vec` and leaving the
//! input slice untouched (the input is borrowed immutably, so the compiler
//! enforces that promise).
//!
//! | Algorithm | Best | Average | Worst | Extra space | Stable |
//! |---|---|---|---|---|---|
//! | [`insertion_sort`] | O(n) | O(n²) | O(n²) | O(1) | yes |
//! | [`merge_sort`] | O(n log n) | O(n log n) | O(n log n) | O(n) | yes |
//! | [`quick_sort`] | O(n) | O(n log n) | O(n²) (very unlikely) | O(log n) stack | no |
//! | [`heap_sort`] | O(n log n) | O(n log n) | O(n log n) | O(1) | no |
//! | [`counting_sort`] | O(n + k) | O(n + k) | O(n + k) | O(k) | yes |
//!
//! (`k` is the value range `max - min + 1`; the extra-space column ignores
//! the output copy every function makes.)
//!
//! In real code use `slice::sort` (stable) or `slice::sort_unstable`.

use crate::DsaError;

/// Largest `max - min + 1` that [`counting_sort`] will allocate a table for.
pub const COUNTING_SORT_MAX_RANGE: u128 = 1 << 24;

/// Insertion sort: grow a sorted prefix one element at a time, sliding each
/// new element left past every larger one.
///
/// O(n²) comparisons in general but O(n) on already sorted input, which is
/// why production sorts use it for short runs. Stable.
///
/// ```
/// use dsa::algorithms::sorting::insertion_sort;
/// assert_eq!(insertion_sort(&[3, 1, 2]), vec![1, 2, 3]);
/// ```
pub fn insertion_sort<T: Ord + Clone>(input: &[T]) -> Vec<T> {
    let mut items = input.to_vec();
    for i in 1..items.len() {
        // Invariant: items[..i] is sorted. Swap the new element leftwards
        // while it is strictly smaller (strict `<` keeps the sort stable).
        let mut j = i;
        while j > 0 && items[j] < items[j - 1] {
            items.swap(j, j - 1);
            j -= 1;
        }
    }
    items
}

/// Merge sort: split in half, sort each half recursively, merge the two
/// sorted halves.
///
/// Always O(n log n): the recursion has log n levels and each level merges
/// n elements. Needs O(n) extra space for merging. Stable, because on ties
/// the merge takes from the left half first.
///
/// ```
/// use dsa::algorithms::sorting::merge_sort;
/// assert_eq!(merge_sort(&[5, -1, 5, 0]), vec![-1, 0, 5, 5]);
/// ```
pub fn merge_sort<T: Ord + Clone>(input: &[T]) -> Vec<T> {
    if input.len() <= 1 {
        return input.to_vec();
    }
    let (left, right) = input.split_at(input.len() / 2);
    merge(&merge_sort(left), &merge_sort(right))
}

/// Merges two sorted slices into one sorted `Vec`. O(a + b).
fn merge<T: Ord + Clone>(left: &[T], right: &[T]) -> Vec<T> {
    let mut out = Vec::with_capacity(left.len() + right.len());
    let (mut i, mut j) = (0, 0);
    while i < left.len() && j < right.len() {
        // `<=` (not `<`) prefers the left element on ties: that is stability.
        if left[i] <= right[j] {
            out.push(left[i].clone());
            i += 1;
        } else {
            out.push(right[j].clone());
            j += 1;
        }
    }
    out.extend_from_slice(&left[i..]);
    out.extend_from_slice(&right[j..]);
    out
}

/// Quick sort with a median-of-three pivot and a three-way partition.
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
/// use dsa::algorithms::sorting::quick_sort;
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
            std::cmp::Ordering::Less => {
                slice.swap(lt, i);
                lt += 1;
                i += 1;
            }
            std::cmp::Ordering::Greater => {
                gt -= 1;
                slice.swap(i, gt);
                // Do not advance i: the element swapped in is still unknown.
            }
            std::cmp::Ordering::Equal => i += 1,
        }
    }
    (lt, gt)
}

/// Heap sort: build a max-heap in the array, then repeatedly swap the
/// maximum to the end and restore the heap on the shrinking prefix.
///
/// O(n log n) in every case with O(1) extra space. Not stable.
///
/// ```
/// use dsa::algorithms::sorting::heap_sort;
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

/// Counting sort for integers: count how often each value occurs, then
/// write the values out in order. No comparisons at all.
///
/// O(n + k) time and O(k) space where `k = max - min + 1`, so it shines when
/// the range is small (ages, scores, bytes) and is wasteful otherwise.
///
/// # Errors
/// [`DsaError::RangeTooLarge`] when `k` exceeds [`COUNTING_SORT_MAX_RANGE`],
/// instead of trying to allocate a huge table.
///
/// ```
/// use dsa::algorithms::sorting::counting_sort;
/// assert_eq!(counting_sort(&[3, -1, 3, 0]), Ok(vec![-1, 0, 3, 3]));
/// assert!(counting_sort(&[i64::MIN, i64::MAX]).is_err());
/// ```
pub fn counting_sort(input: &[i64]) -> Result<Vec<i64>, DsaError> {
    let (Some(&min), Some(&max)) = (input.iter().min(), input.iter().max()) else {
        return Ok(Vec::new());
    };
    // i128 because `max - min` overflows i64 for extreme inputs.
    let range = (i128::from(max) - i128::from(min) + 1) as u128;
    if range > COUNTING_SORT_MAX_RANGE {
        return Err(DsaError::RangeTooLarge {
            range,
            limit: COUNTING_SORT_MAX_RANGE,
        });
    }
    // Both casts are safe: range <= 2^24 and each offset is < range.
    let mut counts = vec![0usize; range as usize];
    for &value in input {
        counts[(i128::from(value) - i128::from(min)) as usize] += 1;
    }
    let mut out = Vec::with_capacity(input.len());
    for (offset, &count) in counts.iter().enumerate() {
        let value = (i128::from(min) + offset as i128) as i64;
        out.extend(std::iter::repeat_n(value, count));
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    type Sorter = fn(&[i64]) -> Vec<i64>;

    fn all_sorters() -> Vec<(&'static str, Sorter)> {
        vec![
            ("insertion", insertion_sort::<i64>),
            ("merge", merge_sort::<i64>),
            ("quick", quick_sort::<i64>),
            ("heap", heap_sort::<i64>),
            ("counting", |xs| counting_sort(xs).expect("small range")),
        ]
    }

    #[test]
    fn sorts_edge_cases() {
        let cases: [&[i64]; 7] = [
            &[],
            &[7],
            &[1, 2, 3, 4, 5],
            &[5, 4, 3, 2, 1],
            &[3, 1, 3, 2, 1, 3],
            &[0, -5, 12, -1, 7, -5],
            &[4, 4, 4, 4],
        ];
        for (name, sort) in all_sorters() {
            for input in cases {
                let mut expected = input.to_vec();
                expected.sort();
                assert_eq!(sort(input), expected, "{name} sort on {input:?}");
            }
        }
    }

    #[test]
    fn input_is_not_mutated() {
        let input = vec![3, 1, 2];
        for (_, sort) in all_sorters() {
            let _ = sort(&input);
            assert_eq!(input, vec![3, 1, 2]);
        }
    }

    #[test]
    fn merge_and_insertion_sort_are_stable() {
        // Sort pairs by key only; equal keys must keep their original order.
        #[derive(Clone, Debug, PartialEq, Eq)]
        struct Item(i32, char);
        impl PartialOrd for Item {
            fn partial_cmp(&self, other: &Self) -> Option<std::cmp::Ordering> {
                Some(self.cmp(other))
            }
        }
        impl Ord for Item {
            fn cmp(&self, other: &Self) -> std::cmp::Ordering {
                self.0.cmp(&other.0)
            }
        }
        let input = [Item(2, 'a'), Item(1, 'b'), Item(2, 'c'), Item(1, 'd')];
        let expected = vec![Item(1, 'b'), Item(1, 'd'), Item(2, 'a'), Item(2, 'c')];
        assert_eq!(merge_sort(&input), expected);
        assert_eq!(insertion_sort(&input), expected);
    }

    #[test]
    fn quick_sort_handles_adversarial_shapes() {
        let ascending: Vec<i64> = (0..5_000).collect();
        let descending: Vec<i64> = (0..5_000).rev().collect();
        let equal = vec![1_i64; 5_000];
        assert_eq!(quick_sort(&ascending), ascending);
        assert_eq!(quick_sort(&descending), ascending);
        assert_eq!(quick_sort(&equal), equal);
    }

    #[test]
    fn sorts_strings_too() {
        let words = ["pear", "apple", "fig"];
        assert_eq!(merge_sort(&words), vec!["apple", "fig", "pear"]);
        assert_eq!(quick_sort(&words), vec!["apple", "fig", "pear"]);
    }

    #[test]
    fn counting_sort_rejects_huge_ranges() {
        assert!(matches!(
            counting_sort(&[0, 1 << 40]),
            Err(DsaError::RangeTooLarge { .. })
        ));
        assert_eq!(counting_sort(&[]), Ok(vec![]));
    }
}
