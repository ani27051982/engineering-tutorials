//! # Shell sort
//!
//! Insertion sort over shrinking gaps. With a large gap, elements jump far
//! towards their place in few moves; the final gap of 1 is a plain
//! insertion sort on input that is by then almost sorted. Uses Shell's
//! original gaps `n/2, n/4, ..., 1`. O(n²) worst case with these gaps,
//! O(1) extra space, not stable.
//!
//! Author: Animesh Kumar Dubey

/// Shell sort with Shell's gap sequence `n/2, n/4, ..., 1`: returns a new
/// sorted `Vec`; the input is not modified.
///
/// Each pass is a *gapped* insertion sort: `items[i]` is compared with
/// `items[i - gap]`, `items[i - 2*gap]`, ... After the pass, every
/// sub-sequence of elements `gap` apart is sorted ("gap-sorted"), and a
/// later pass never undoes that. The last pass (gap 1) guarantees the
/// result is sorted.
///
/// O(n²) worst case with these gaps (better sequences such as Ciura's or
/// `3^k − 1)/2` reach about O(n^1.3)), O(1) extra space. Not stable: a long
/// jump can carry an element past an equal one.
///
/// ```
/// use dsa::algorithms::sorting::shellsort::shell_sort;
/// assert_eq!(shell_sort(&[9, 8, 7, 1, 2, 3]), vec![1, 2, 3, 7, 8, 9]);
/// ```
pub fn shell_sort<T: Ord + Clone>(input: &[T]) -> Vec<T> {
    let mut items = input.to_vec();
    let mut gap = items.len() / 2;
    while gap > 0 {
        for i in gap..items.len() {
            // Gapped insertion: slide items[i] left in steps of `gap` while
            // the element `gap` positions before it is strictly larger.
            let mut j = i;
            while j >= gap && items[j] < items[j - gap] {
                items.swap(j, j - gap);
                j -= gap;
            }
        }
        gap /= 2;
    }
    items
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::algorithms::sorting::testsupport::check_sorts_i64;

    #[test]
    fn sorts_edge_cases_without_mutating_input() {
        check_sorts_i64("shell_sort", shell_sort);
    }

    #[test]
    fn sorts_every_permutation_of_five() {
        // Small but exhaustive: 120 inputs, every gap path.
        let mut values = [0, 1, 2, 3, 4];
        let mut count = 0;
        permute(&mut values, 0, &mut |p| {
            assert_eq!(shell_sort(p), vec![0, 1, 2, 3, 4], "{p:?}");
            count += 1;
        });
        assert_eq!(count, 120);
    }

    fn permute(values: &mut [i32; 5], k: usize, visit: &mut impl FnMut(&[i32])) {
        if k == values.len() {
            visit(values);
            return;
        }
        for i in k..values.len() {
            values.swap(k, i);
            permute(values, k + 1, visit);
            values.swap(k, i);
        }
    }

    #[test]
    fn sorts_a_longer_reversed_input() {
        let reversed: Vec<i64> = (0..257).rev().collect();
        assert_eq!(shell_sort(&reversed), (0..257).collect::<Vec<_>>());
    }
}
