# Timsort (R)

File: [`tim_sort.R`](tim_sort.R) · functions `tim_sort(xs)`,
`tim_sort_by_key(records, key)`, constant `TIM_SORT_MIN_RUN` (32)

## What it is
The hybrid stable sort behind Python's `sorted()` and Java's object sort.
Real data often contains already sorted stretches ("runs"); Timsort finds
them, makes short ones longer with insertion sort, and merges runs in an
order that keeps merges balanced. This lesson is simplified: fixed
MIN_RUN = 32 and no galloping (a speed-up that does not change the output).

## How it works
1. **Find a run** from the current position: non-descending
   (`a[i] <= a[i+1]`) or STRICTLY descending (`a[i] > a[i+1]`). A strictly
   descending run is reversed in place; a non-strict one never is (reversing
   `5a 5b` would swap equal keys).
2. **Extend short runs** to `min(32, remaining)` elements with binary
   insertion sort, inserting AFTER equal keys (upper bound) for stability.
3. **Push** `(start, length)` on a run stack and **merge** while the
   invariants fail. With lengths `…, W, Z, Y, X` (X on top): if `Z <= Y + X`
   or `W <= Z + Y`, merge Y with the smaller of Z and X; else if `Y <= X`,
   merge Y and X. Run lengths then grow at least like Fibonacci numbers down
   the stack, so it stays O(log n) deep. (The `W` check is the 2015 fix for a
   bug found by formal verification.)
4. **Collapse** the stack at the end. Every merge takes from the LEFT run on
   ties, so the sort is stable.

## Complexity
| Best (sorted or few runs) | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n) | O(n log n) | O(n log n) | O(n) | yes |

## When to use it
It is the default general-purpose stable sort of several languages: great on
real data with existing order, never worse than O(n log n). In R you get a
stable sort from `order()` / `sort(method = "radix")`; this lesson shows how
Timsort works.

## API
| Function | Returns |
|---|---|
| `tim_sort(xs)` | new ascending numeric vector |
| `tim_sort_by_key(records, key = core_first_field)` | records reordered by `key(record)`, stably |

## Usage
```r
source("load_all.R")
tim_sort(c(5, 6, 7, 1, 2, 3, 9, 8))   # 1 2 3 5 6 7 8 9
tim_sort_by_key(list(list(5, "a"), list(5, "b"), list(4, "c")))   # (4,c) (5,a) (5,b)
```

## Common mistakes
* Reversing a non-strictly descending run: breaks stability (named
  regression `tim_sort_reverses_non_strict_descending_run`).
* Lower bound instead of upper bound in binary insertion: equal keys swap.
* Merging taking the right element on ties.
* Testing only short inputs: anything under 32 elements is one insertion
  sort and never reaches the merge code (the fixtures have 64+ elements).

## How to run
[`tim_sort.R`](tim_sort.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/sorting/timsort/tim_sort.R
```

## Related lessons
[insertionsort](../insertionsort/README.md), [mergesort](../mergesort/README.md)
(Timsort is both, glued together), [radixsort](../radixsort/README.md).
