# Radix sort (R)

File: [`radix_sort.R`](radix_sort.R) · functions `radix_sort(xs)`,
`radix_sort_by_key(records, key)`

## What it is
A non-comparison sort for whole numbers. LSD (least significant digit
first) radix sort orders the numbers by their last digit, then by the tens
digit, and so on; every pass is a STABLE distribution by one digit.

## How it works
1. Shift every key by the minimum, `key - min >= 0`, so negative numbers need
   no special case. Digits are taken from the shifted key; we move whole
   elements (their positions), so nothing has to be un-shifted.
2. `place = 1`. Repeat:
   * digit of each element: `((key - min) %/% place) %% 10`;
   * count the digits, prefix-sum the counts into the last slot of each digit;
   * walk the elements RIGHT TO LEFT, putting each into its digit's last free
     slot (this keeps equal digits in their current order);
   * `place = place * 10`; stop once `place > max - min` (at least one pass).

Why it works: after the pass on digit d the elements are ordered by their
last d digits, because ties on digit d keep the order from earlier digits.

## Complexity
| Time | Extra space | Stable |
|---|---|---|
| O(d·(n + 10)), d = digits of max − min | O(n + 10) | yes |

## When to use it
Many integers (or fixed-length strings) with few digits: ids, dates,
zip codes. When d is larger than about log2(n), a comparison sort wins.

## API
| Function | Returns |
|---|---|
| `radix_sort(xs)` | new ascending numeric vector; `tutorial_value_error` for non-whole numbers |
| `radix_sort_by_key(records, key = core_first_field)` | records reordered by a whole-number key, stably |

## Usage
```r
source("load_all.R")
radix_sort(c(170, 45, 75, -90, 802, 24, 2, 66))   # -90 2 24 45 66 75 170 802
radix_sort_by_key(list(list(10, "a"), list(-5, "b"), list(10, "c")))   # (-5,b) (10,a) (10,c)
```

## Common mistakes
* Taking digits of negative keys directly: `-45 %% 10` is 5 in R but -5 in C
  and Java. Shifting by the minimum avoids the question (named regression
  `radix_sort_negative_numbers`).
* A pass that is not stable (e.g. placing left to right into end slots): the
  previous digits' order is lost.
* 32-bit overflow of `max - min` (up to 2·10^9 here). R doubles are exact to
  2^53, so this R version is safe there.
* Rounding once `max - min` passes 2^53 (keys near -2^53 and 2^53 together):
  the shifted keys of neighbours become equal and they can come out in the wrong
  order. For such a span the lesson sorts the negatives and the rest
  separately and joins them.

## How to run
[`radix_sort.R`](radix_sort.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/sorting/radixsort/radix_sort.R
```

## Related lessons
[countingsort](../countingsort/README.md) (one pass of radix sort),
[bucketsort](../bucketsort/README.md).
