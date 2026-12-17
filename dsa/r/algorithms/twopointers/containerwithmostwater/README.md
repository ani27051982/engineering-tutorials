# Container with most water (R)

File: [`max_area.R`](max_area.R) · function `max_area(heights)`

## What it is
Vertical lines stand at positions `0..n-1` with the given heights. Pick two
lines that, with the x-axis, hold the most water:
maximise `(j - i) * min(h[i], h[j])`.

## How it works
1. Start with the widest container: `i` at the left end, `j` at the right end.
2. Record its area.
3. Move the pointer at the **shorter** line inwards. Moving the taller one
   can never help: the width shrinks and the height is still capped by the
   shorter line.
4. Repeat until the pointers meet.

## Complexity
O(n) time, O(1) space (O(n²) for trying every pair).

## When to use it
The classic example of a two-pointer argument where each step provably
discards only pairs that cannot be optimal.

## API
`max_area(heights)`: the largest area, `0` for fewer than two lines.

## Usage
```r
source("load_all.R")
max_area(c(1, 8, 6, 2, 5, 4, 8, 3, 7))   # 49 (lines 1 and 8: width 7, height 7)
```

## Common mistakes
* Moving the taller side, which can skip the optimum.
* Confusing it with "trapping rain water" (which sums water over all bars).
* Using `max(h[i], h[j])` instead of `min`.

## How to run
[`max_area.R`](max_area.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/twopointers/containerwithmostwater/max_area.R
```
