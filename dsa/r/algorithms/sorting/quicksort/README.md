# Quick sort (R)

File: [`quick_sort.R`](quick_sort.R) · function `quick_sort(xs)`

## What it is
Pick a pivot, partition the vector into `< pivot | == pivot | > pivot`, and
sort the two outer parts the same way. The fastest general-purpose
comparison sort in practice.

## How it works
1. Choose the pivot as the **median of three** (first, middle, last value
   of the range), so sorted or reversed input still splits in the middle.
2. **Three-way partition** (Dutch national flag) with three pointers
   `lt`, `i`, `gt`: smaller values are swapped to the front, larger ones to
   the back, equal ones stay in the middle.
3. The middle block is final. **Recurse into the smaller** outer part and
   loop on the larger one, so the recursion is at most log2(n) deep.

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n) (all keys equal) | O(n log n) | O(n²) (very unlikely with median-of-three) | O(log n) | no |

## When to use it
General-purpose in-memory sorting where stability does not matter. Its
inner loop is tiny and cache-friendly, which is why many standard libraries
use a quick sort variant.

## API
`quick_sort(xs)`: new ascending numeric vector; the input is untouched.

## Usage
```r
source("load_all.R")
quick_sort(c(3, 6, 1, 8, 1, 9, 2))   # 1 1 2 3 6 8 9
quick_sort(1:10000)                  # fast: no deep recursion on sorted input
```

## R notes
Swaps write to the working vector with `<<-` from nested helpers so R
updates it in place; passing the vector to a helper and returning it would
copy all n elements on every swap.

## Common mistakes
* First-element pivot on sorted input: O(n²) time and n-deep recursion (R
  fails with a C stack error). Guarded by a named regression test.
* Two-way partition with many equal keys: also O(n²); three-way keeps it fast.
* Recursing into both sides: worst-case depth n instead of log n.

## How to run
[`quick_sort.R`](quick_sort.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/sorting/quicksort/quick_sort.R
```
