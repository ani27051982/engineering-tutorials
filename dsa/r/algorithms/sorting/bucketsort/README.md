# Bucket sort (R)

File: [`bucket_sort.R`](bucket_sort.R) · function `bucket_sort(xs)`

## What it is
Spread the values into `n` equal-width buckets covering `[min, max]`, sort
each bucket (they are small on average), and concatenate them.

## How it works
1. `n = length(xs)`, `width = max - min + 1`.
2. For each value x, in input order, its bucket (0-based) is
   `((x - min) * n) %/% width`, in `[0, n - 1]`. The code still caps it at
   `n - 1`, because rounding can lift it to n for a span above 2^52.
3. Insertion-sort each bucket (with the
   [insertionsort](../insertionsort/README.md) lesson) and concatenate.

The bucket mapping is monotone, so everything in bucket b is <= everything in
bucket b + 1. Values are distributed in input order and insertion sort is
stable, so this bucket sort happens to be stable too.

## Complexity
| Best / expected (uniform data) | Worst | Extra space | Stable |
|---|---|---|---|
| O(n) | O(n²) (everything in one bucket) | O(n) | yes (as implemented) |

## When to use it
Values spread roughly evenly over a known range (random floats in [0, 1),
uniformly distributed ids). Skewed data puts most values in one bucket and
falls back to insertion sort's O(n²).

## API
`bucket_sort(xs)`: new ascending numeric vector (whole or fractional numbers).

## Usage
```r
source("load_all.R")
bucket_sort(c(29, 25, 3, 49, 9, 37, 21, 43))   # 3 9 21 25 29 37 43 49
```

## Common mistakes
* Dividing by `max - min` instead of `max - min + 1`: the maximum lands in
  bucket n, one past the end (named regression
  `bucket_sort_maximum_lands_in_bucket_n`).
* R precedence: `%/%` binds tighter than `*`, so `(x - min) * n %/% width`
  means `(x - min) * (n %/% width)`. Parenthesise the product.
* Overflow of `(x - min) * n` in 32-bit languages; R doubles are exact up to
  2^53 and only round after that.
* Trusting the formula alone in floating point: `c(2^53, 0, 5)` puts the
  maximum in bucket n (named regression
  `bucket_sort_rounded_index_reaches_bucket_n`).

## How to run
[`bucket_sort.R`](bucket_sort.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/sorting/bucketsort/bucket_sort.R
```

## Related lessons
[insertionsort](../insertionsort/README.md) (sorts each bucket),
[countingsort](../countingsort/README.md), [radixsort](../radixsort/README.md).
