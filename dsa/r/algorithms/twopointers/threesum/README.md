# Three sum (R)

File: [`three_sum.R`](three_sum.R) · function `three_sum(nums, target)`

## What it is
All **distinct value triplets** `a ≤ b ≤ c`, taken from three different
positions, with `a + b + c == target`. Each triplet is reported once, in
lexicographic order.

## How it works
1. Sort a copy of the input.
2. For each position `i` (skip it when `a[i]` equals `a[i-1]`: the same
   first value would find the same triplets again):
3. Two pointers `lo = i + 1`, `hi = n`. If the sum is too small move `lo`
   right; too large, move `hi` left (the [pair sum](../pairsum/README.md) idea).
4. On a hit, record `c(a[i], a[lo], a[hi])`, move `lo` past every equal
   value, and move `hi` left.
Sorted input makes every triplet ascending and the list lexicographic.

## Complexity
| | Time | Space |
|---|---|---|
| `three_sum` | O(n²) | O(n) for the sorted copy |
| brute force (three loops) | O(n³) | O(1) |

## When to use it
Finding combinations with a fixed total (budgets, chemistry, "3 items that
add up to the gift card"), and as the pattern for k-sum: fix k − 2 values,
run two pointers on the rest.

## When not to
If you only need *whether* a triplet exists, or one triplet, stop at the
first hit. For very large inputs with small value ranges, a counting or
FFT-based method can be faster.

## API
`three_sum(nums, target)`: list of length-3 numeric vectors (`list()` when
there is none or fewer than 3 numbers). The input is not modified.
`tutorial_value_error` for NA or a non-number target.

## Usage
```r
source("load_all.R")
three_sum(c(-1, 0, 1, 2, -1, -4), 0)  # list(c(-1, -1, 2), c(-1, 0, 1))
three_sum(1:6, 10)                    # list(c(1, 3, 6), c(1, 4, 5), c(2, 3, 5))
```

## Common mistakes
* Duplicate triplets: forgetting to skip equal first values, or equal `lo`
  values after a hit.
* Hard-coding the target 0.
* Sorting the caller's vector in place (R copies on modify, but in other
  languages this mutates the input).

## How to run
[`three_sum.R`](three_sum.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/twopointers/threesum/three_sum.R
```

## Related lessons
* [pairsum](../pairsum/README.md): the inner two-pointer step.
* [removeduplicates](../removeduplicates/README.md): the same skip-equal-values idea.
