# Sorting (Rust)

Five sorts in [`mod.rs`](mod.rs). Each takes `&[T]` and returns a **new** sorted `Vec<T>`; the
input is borrowed immutably, so the compiler guarantees it is never mutated.

## Concept

| Algorithm | Idea |
|---|---|
| `insertion_sort` | Grow a sorted prefix; slide each new element left past larger ones. |
| `merge_sort` | Split in half, sort both halves recursively, merge the sorted halves. |
| `quick_sort` | Pick a pivot, partition into `< pivot`, `== pivot`, `> pivot`, sort the outer parts. |
| `heap_sort` | Build a max-heap in place, then repeatedly move the max to the end. |
| `counting_sort` | Count occurrences of each integer value, then write them out in order. |

`quick_sort` uses three defences that every production quicksort needs:

1. **Median-of-three pivot** (first, middle, last), so sorted or reversed input splits evenly.
2. **Three-way partition**, so many equal keys finish in one pass.
3. **Recurse on the smaller part, loop on the larger**, so the recursion depth is at most
   log₂ n even in a bad case.

## When to use which

* Real code: `slice::sort` (stable, merge-based) or `slice::sort_unstable` (quicksort-based).
* `insertion_sort`: tiny or nearly sorted inputs (real sorts use it for short runs).
* `merge_sort`: you need stability or guaranteed O(n log n); it needs O(n) extra memory.
* `quick_sort`: fastest in practice in memory; not stable.
* `heap_sort`: guaranteed O(n log n) with O(1) extra space; not stable, poor cache behaviour.
* `counting_sort`: integers in a small range (ages, scores, bytes).

## Complexity

| Algorithm | Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|---|
| insertion | O(n) | O(n²) | O(n²) | O(1) | yes |
| merge | O(n log n) | O(n log n) | O(n log n) | O(n) | yes |
| quick | O(n) | O(n log n) | O(n²), very unlikely | O(log n) | no |
| heap | O(n log n) | O(n log n) | O(n log n) | O(1) | no |
| counting | O(n + k) | O(n + k) | O(n + k) | O(k) | yes |

`k = max − min + 1`. "Extra space" ignores the output copy every function makes.

## API

```rust
pub fn insertion_sort<T: Ord + Clone>(input: &[T]) -> Vec<T>;
pub fn merge_sort<T: Ord + Clone>(input: &[T]) -> Vec<T>;
pub fn quick_sort<T: Ord + Clone>(input: &[T]) -> Vec<T>;
pub fn heap_sort<T: Ord + Clone>(input: &[T]) -> Vec<T>;
pub fn counting_sort(input: &[i64]) -> Result<Vec<i64>, DsaError>; // RangeTooLarge above 2^24
```

## Usage

```rust
use dsa::algorithms::sorting::{merge_sort, quick_sort, counting_sort};

let data = [29, -3, 14, 0, 14];
assert_eq!(merge_sort(&data), vec![-3, 0, 14, 14, 29]);
assert_eq!(quick_sort(&["pear", "fig"]), vec!["fig", "pear"]);
assert_eq!(counting_sort(&data)?, vec![-3, 0, 14, 14, 29]);
```

## Common mistakes

* Quicksort with a first-element pivot and recursion on both sides: O(n²) time and n-deep
  recursion on sorted input (guarded by `quick_sort_on_10000_sorted_elements_does_not_overflow_the_stack`).
* Two-way partitioning with many equal keys (guarded by `..._10000_equal_elements_...`).
* Using `<` instead of `<=` in the merge step, which silently breaks stability.
* Computing `(lo + hi) / 2` or `max - min` in a type that can overflow.
