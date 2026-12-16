# Counting sort (R)

File: [`counting_sort.R`](counting_sort.R) · function `counting_sort(xs)`

## What it is
A non-comparison sort for whole numbers: count how often each value occurs,
then write the values back in increasing order.

## How it works
1. Find `low = min(xs)` and the range `k = max - min + 1`.
2. Make `k` zero counters; for each value `x` increment counter `x - low + 1`
   (the shift by `low` lets negative numbers use valid R positions).
3. Walk the counters from small to large and write each value as many times
   as it was counted.

## Complexity
| Time | Extra space | Stable |
|---|---|---|
| O(n + k) | O(k) | yes (as a counting pass; this version writes values, not records) |

It beats the O(n log n) lower bound because it never compares two elements.

## When to use it
Whole numbers in a small range compared with n: ages, exam scores, small
ids, bytes. It is also the inner step of radix sort.

## API
`counting_sort(xs)`: new ascending numeric vector; fractions →
`tutorial_value_error`.

## Usage
```r
source("load_all.R")
counting_sort(c(3, -1, 3, 0))   # -1 0 3 3
```

## Common mistakes
* Using it when the range is huge (`c(1, 1e9)` allocates a billion counters).
* Forgetting the offset for negative values.
* Accepting fractional numbers, which have no counter to go into.
