# Counting sort (R)

File: [`counting_sort.R`](counting_sort.R) · functions `counting_sort(xs)`,
`counting_sort_by_key(records, key)`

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
| O(n + k) | O(n + k) | yes: `counting_sort_by_key` places records right to left |

It beats the O(n log n) lower bound because it never compares two elements.

## When to use it
Whole numbers in a small range compared with n: ages, exam scores, small
ids, bytes. It is also the inner step of radix sort.

## API
`counting_sort(xs)`: new ascending numeric vector; fractions →
`tutorial_value_error`.
`counting_sort_by_key(records, key = core_first_field)`: the stable,
record-moving version. It turns the counts into prefix sums (the LAST slot
of each key), then walks the input RIGHT TO LEFT, putting each record into
its key's last free slot, which keeps equal keys in input order. This is the
form radix sort uses for each digit.

## Usage
```r
source("load_all.R")
counting_sort(c(3, -1, 3, 0))   # -1 0 3 3
counting_sort_by_key(list(list(3, "a"), list(1, "b"), list(3, "c")))   # (1,b) (3,a) (3,c)
```

## Common mistakes
* Using it when the range is huge (`c(1, 1e9)` allocates a billion counters).
* Forgetting the offset for negative values.
* Accepting fractional numbers, which have no counter to go into.
* Placing records LEFT to right into end slots: equal keys come out
  reversed (named regression `counting_sort_forward_placement_unstable`).

## How to run
[`counting_sort.R`](counting_sort.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/sorting/countingsort/counting_sort.R
```
