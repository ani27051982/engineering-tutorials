# Searching (R)

File: [`searching.R`](searching.R) · functions `linear_search`,
`binary_search`, `lower_bound`, `search_rotated`, `integer_sqrt`

## Concept
* **Linear search** checks every element: works on any order.
* **Binary search** halves a sorted search window each step. This version
  returns the **leftmost** match by building on `lower_bound`.
* **Lower bound** returns the first position whose value is ≥ target, i.e.
  where the target would be inserted to keep the vector sorted.
* **Search in a rotated sorted array** (e.g. `4 5 6 7 0 1 2`): one half of the
  window is always sorted; decide which side can hold the target.
* **Integer square root** by "binary search on the answer": search the range of
  possible answers for the largest r with r² ≤ n.

Returned positions are 0-based; `-1` means not found.

## When to use
Linear search for small or unsorted data; binary search / lower bound when
the data is sorted and you search more than once; binary search on the
answer whenever a yes/no predicate flips exactly once over a range.

## Complexity
| Function | Time | Space |
|---|---|---|
| `linear_search` | O(n) | O(1) |
| `binary_search`, `lower_bound`, `search_rotated` | O(log n) | O(1) |
| `integer_sqrt(n)` | O(log n) | O(1) |

## API
| Function | Returns |
|---|---|
| `linear_search(xs, target)` | first 0-based index or `-1` |
| `binary_search(sorted, target)` | leftmost 0-based index or `-1` |
| `lower_bound(sorted, target)` | insertion point in `[0, length(sorted)]` |
| `search_rotated(rotated, target)` | 0-based index or `-1` (distinct values) |
| `integer_sqrt(n)` | `floor(sqrt(n))` for a non-negative whole number |

## Usage
```r
source("load_all.R")
binary_search(c(1, 2, 2, 2, 3), 2)   # 1 (leftmost)
lower_bound(c(1, 3, 5), 4)           # 2
search_rotated(c(4, 5, 6, 7, 0, 1, 2), 1)  # 5
integer_sqrt(99)                     # 9
```

## Common mistakes
* Returning any matching index instead of the leftmost one.
* `while (lo <= hi)` with `hi <- mid` (infinite loop); keep one consistent
  convention, here the half-open window `[lo, hi)`.
* In "search on the answer", rounding `mid` down while setting `lo <- mid`
  never makes progress; round up.
* Mixing 0-based results with R's 1-based indexing: `xs[pos + 1]` reads the
  element at a 0-based position.
