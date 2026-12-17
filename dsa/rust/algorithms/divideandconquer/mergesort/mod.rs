//! # Merge sort, counting inversions
//!
//! An *inversion* is a pair of positions `i < j` with `items[i] > items[j]`:
//! a measure of how unsorted a list is (0 when sorted, n(n-1)/2 when
//! reversed). Counting them pair by pair is O(n²); merge sort counts them
//! for free while merging, in O(n log n).
//!
//! The sorting lesson [`crate::algorithms::sorting::mergesort`] explains the
//! sort itself; this lesson is about the *divide and conquer* framing:
//! inversions = inversions inside the left half + inside the right half +
//! the pairs that straddle the split, and the merge step counts the last
//! kind.
//!
//! Author: Animesh Kumar Dubey

/// The result of [`merge_sort_count_inversions`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SortedWithInversions {
    /// The input, sorted ascending.
    pub sorted: Vec<i64>,
    /// The number of pairs `i < j` with `items[i] > items[j]`.
    pub inversions: u64,
}

/// Sorts `items` (returning a new `Vec`) and counts its inversions.
/// **Equal values are not inversions.**
///
/// Split in half, sort and count each half recursively, then merge. While
/// merging the sorted halves `left` and `right`:
///
/// * on `left[i] <= right[j]` take from the **left** (taking from the right
///   on a tie would count equal pairs as inversions);
/// * on taking `right[j]`, every remaining left element `left[i..]` is
///   greater than it and sits before it in the input: add `left.len() - i`
///   (adding just 1 undercounts).
///
/// O(n log n) time, O(n) extra space; recursion depth ⌈log₂ n⌉.
///
/// ```
/// use dsa::algorithms::divideandconquer::mergesort::merge_sort_count_inversions;
/// let result = merge_sort_count_inversions(&[2, 4, 1, 3, 5]);
/// assert_eq!(result.sorted, vec![1, 2, 3, 4, 5]);
/// assert_eq!(result.inversions, 3); // (2,1), (4,1), (4,3)
/// ```
pub fn merge_sort_count_inversions(items: &[i64]) -> SortedWithInversions {
    let mut sorted = items.to_vec();
    let mut buffer = vec![0; items.len()];
    let inversions = sort_and_count(&mut sorted, &mut buffer);
    SortedWithInversions { sorted, inversions }
}

/// Sorts `a` in place (using `buffer`, same length, as scratch space) and
/// returns its inversion count.
fn sort_and_count(a: &mut [i64], buffer: &mut [i64]) -> u64 {
    let n = a.len();
    if n <= 1 {
        return 0;
    }
    let mid = n / 2;
    let mut count = {
        let (left, right) = a.split_at_mut(mid);
        let (left_buf, right_buf) = buffer.split_at_mut(mid);
        sort_and_count(left, left_buf) + sort_and_count(right, right_buf)
    };
    let (mut i, mut j) = (0, mid);
    for slot in buffer.iter_mut() {
        if j == n || (i < mid && a[i] <= a[j]) {
            *slot = a[i];
            i += 1;
        } else {
            *slot = a[j];
            // a[i..mid] are all greater than a[j] and come before it.
            count += (mid - i) as u64;
            j += 1;
        }
    }
    a.copy_from_slice(buffer);
    count
}

#[cfg(test)]
mod tests {
    use super::*;

    fn brute_force(items: &[i64]) -> u64 {
        let mut count = 0;
        for i in 0..items.len() {
            for j in i + 1..items.len() {
                if items[i] > items[j] {
                    count += 1;
                }
            }
        }
        count
    }

    #[test]
    fn empty_and_single() {
        assert_eq!(merge_sort_count_inversions(&[]).inversions, 0);
        let one = merge_sort_count_inversions(&[9]);
        assert_eq!((one.sorted, one.inversions), (vec![9], 0));
    }

    #[test]
    fn sorted_and_reversed() {
        assert_eq!(merge_sort_count_inversions(&[1, 2, 3, 4]).inversions, 0);
        let reversed = merge_sort_count_inversions(&[5, 4, 3, 2, 1]);
        assert_eq!(reversed.sorted, vec![1, 2, 3, 4, 5]);
        assert_eq!(reversed.inversions, 10);
    }

    #[test]
    fn equal_values_are_not_inversions() {
        assert_eq!(merge_sort_count_inversions(&[2, 2, 2, 2]).inversions, 0);
        assert_eq!(merge_sort_count_inversions(&[3, 1, 3, 1]).inversions, 3);
    }

    #[test]
    fn matches_brute_force() {
        let items = [8, -3, 5, 5, 0, 12, -3, 7, 1, 9, 2, 2];
        let result = merge_sort_count_inversions(&items);
        assert_eq!(result.inversions, brute_force(&items));
        let mut expected = items.to_vec();
        expected.sort();
        assert_eq!(result.sorted, expected);
    }

    #[test]
    fn does_not_mutate_input() {
        let items = vec![3, 1, 2];
        let _ = merge_sort_count_inversions(&items);
        assert_eq!(items, vec![3, 1, 2]);
    }
}
