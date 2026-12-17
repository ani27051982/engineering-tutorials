# Counting sort (Rust)

`counting_sort`, `counting_sort_by_key` and `COUNTING_SORT_MAX_RANGE` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `sorting_countingsort`.

```bash
cd dsa/rust
cargo run --example sorting_countingsort    # or: make run EXAMPLE=sorting_countingsort
```

## What it is

A sort for integer keys that never compares two elements: it counts how many times each key
occurs, turns the counts into positions, and drops every element straight into its slot. That
beats the O(n log n) lower bound for comparison sorts when the key range is small. Because it can
be made **stable**, it is also the per-digit step inside radix sort.

## How it works

1. Find `min` and `max` of the keys; the range is `k = max − min + 1` (computed in `i128`, since
   `max − min` can overflow `i64`).
2. If `k` exceeds `COUNTING_SORT_MAX_RANGE` (2²⁴), return `Err(DsaError::RangeTooLarge)` rather
   than allocating a huge table.
3. `ends[key − min] += 1` for every element, then prefix sums: `ends[v]` becomes the position
   *one past* the last slot of key `v` in the output.
4. Walk the input **right to left**: decrement `ends[key − min]` and put the element there. The
   last element with a key takes that key's last slot, so equal keys keep their input order
   (stability).
5. `counting_sort` on plain integers is `counting_sort_by_key` with the value as its own key.

```
keys  [3, 1, 3, 2]   counts 1:1 2:1 3:2   ends 1:1 2:2 3:4
right to left: 2 → slot 1, 3 → slot 3, 1 → slot 0, 3 → slot 2  →  [1, 2, 3, 3]
```

## Complexity

| | |
|---|---|
| Time | O(n + k) |
| Extra space | O(n + k): the table and the output order |
| Stable | yes (right-to-left placement) |

## When to use it

Integers (or keys mapped to integers) in a small known range: ages, exam scores, bytes, ratings,
or records sorted by such a key. With a wide range (`k ≫ n`) the table dominates and a comparison
sort (or radix sort) is better; the shared fixtures exclude it from the wide-range cases for that
reason.

## Usage

```rust
use dsa::algorithms::sorting::countingsort::{counting_sort, counting_sort_by_key};

assert_eq!(counting_sort(&[4, -2, 2, 8, 3, 3, 1])?, vec![-2, 1, 2, 3, 3, 4, 8]);
assert!(counting_sort(&[0, 1 << 40]).is_err()); // range too large
let records = [(2, "b"), (1, "z"), (2, "a")];
assert_eq!(counting_sort_by_key(&records, |r| r.0)?, vec![(1, "z"), (2, "b"), (2, "a")]);
```

## Common mistakes

* Assuming values start at 0: negative numbers need the `− min` offset.
* Placing left to right with *end* positions: every group of equal keys comes out reversed
  (named bug `counting_sort_places_right_to_left_to_stay_stable`).
* Computing `max − min` in the input type, which overflows for extreme values.
* Allocating the table without a size check: one outlier can request gigabytes.

## Related lessons

[radixsort](../radixsort/README.md) (a stable counting pass per digit),
[bucketsort](../bucketsort/README.md) (ranges of values per bucket instead of one value).
