# Jump search (R)

File: [`jump_search.R`](jump_search.R) · function `jump_search(xs, target)`

## What it is
A search on a sorted vector that jumps ahead in blocks of `floor(sqrt(n))`
elements until it passes the target, then scans the one block that can hold
it. It returns the LEFTMOST index of the target (0-based), or -1.

## How it works
1. Empty vector: -1. Otherwise `step = floor(sqrt(n))`, computed exactly with
   `integer_sqrt()` from [binarysearchonanswer](../binarysearchonanswer/README.md).
2. Blocks are `[prev, end)`, starting with `prev = 0, end = step`. While
   `end < n` and the block's LAST element `items[end - 1]` is below the
   target, jump: `prev = end, end = end + step`.
3. Scan `[prev, min(end, n))` left to right: return the first index equal to
   the target; stop with -1 at the first element greater than it.

Every block jumped over ends below the target, so no copy of it can be
there: the first copy is in the block where the jumping stopped.

## Complexity
| Time | Extra space |
|---|---|
| O(√n): at most √n jumps plus one block of √n | O(1) |

## When to use it
Sorted data where moving forward is cheap but going back is expensive (a
tape, a singly linked structure with skip pointers, a slow disk). In memory,
binary search's O(log n) is better.

## API
`jump_search(xs, target)`: 0-based index of the first occurrence or -1;
`tutorial_value_error` for `NA` input or a target that is not one number.

## Usage
```r
source("load_all.R")
jump_search(c(0, 1, 1, 2, 3, 5, 8, 13, 21), 1)   # 1
jump_search(c(0, 1, 1, 2, 3, 5, 8, 13, 21), 4)   # -1
```

## Common mistakes
* Jumping while `items[end] < target` (the first element of the NEXT block):
  with duplicates straddling a block boundary you land past the leftmost
  copy (named regression `jump_search_returns_non_leftmost_duplicate`).
* `step = floor(sqrt(n))` with floating point: fine for small n, but the
  exact integer square root never rounds wrong.
* Forgetting that `step` must be at least 1, or not handling the empty vector.

## How to run
[`jump_search.R`](jump_search.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/searching/jumpsearch/jump_search.R
```

## Related lessons
[binarysearch](../binarysearch/README.md), [exponentialsearch](../exponentialsearch/README.md),
[linearsearch](../linearsearch/README.md) (the scan inside one block).
