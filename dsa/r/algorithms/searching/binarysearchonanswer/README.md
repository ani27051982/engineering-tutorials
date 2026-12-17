# Binary search on the answer (R)

Files: [`integer_sqrt.R`](integer_sqrt.R), [`ship_within_days.R`](ship_within_days.R),
[`min_eating_speed.R`](min_eating_speed.R) · functions `integer_sqrt(n)`,
`ship_within_days(weights, days)`, `min_eating_speed(piles, h)`

## What it is
Binary search does not need an array. If a yes/no question about a
candidate answer is "no, no, ..., no, yes, yes, ..." as the candidate
grows (or the other way round), binary search finds where it flips in
O(log range) steps. Three worked examples:
* **integer square root**: the largest `r` with `r * r <= n`;
* **ship within days**: the smallest ship capacity that ships all packages,
  in order, within `days` days;
* **Koko eating bananas**: the slowest eating speed that finishes every pile
  within `h` hours.

## How it works
`integer_sqrt(n)`:
1. The answer lies in `[lo, hi] = [0, n]`. Invariant: `lo * lo <= n`, and
   every `r > hi` has `r * r > n`.
2. While `lo < hi`: take `mid = lo + (hi - lo + 1) %/% 2` (rounded UP).
3. If `mid * mid <= n` the answer is at least `mid`: `lo = mid`;
   otherwise it is below `mid`: `hi = mid - 1`.

`ship_within_days(weights, days)`:
1. A capacity below `max(weights)` can never carry the heaviest package; with
   `sum(weights)` one day suffices. Search `[max, sum]`.
2. Feasibility test (greedy, O(n)): load packages in order, start a new day
   when the next one would exceed the capacity; count the days.
3. Binary-search the FIRST capacity whose day count is <= `days`.

`min_eating_speed(piles, h)`:
1. A pile of `p` bananas takes `ceiling(p / k)` hours at speed `k`, computed
   exactly as `(p + k - 1) %/% k`. Search `[1, max(piles)]` (at `max` every
   pile takes one hour).
2. Binary-search the FIRST `k` with total hours <= `h`.

## Complexity
| Function | Time | Extra space |
|---|---|---|
| `integer_sqrt(n)` | O(log n) | O(1) |
| `ship_within_days(weights, days)` | O(n log(sum of weights)) | O(1) |
| `min_eating_speed(piles, h)` | O(n log(max pile)) | O(1) |

## When to use it
Whenever you can test a candidate answer cheaply and the test is monotone:
capacities, speeds, deadlines, "largest minimum distance", square and k-th
roots. Ask "if X works, does every bigger X work too?"; if yes, binary
search the answer.

## API
| Function | Returns | Errors (`tutorial_value_error`) |
|---|---|---|
| `integer_sqrt(n)` | `floor(sqrt(n))` | `n` negative or not whole |
| `ship_within_days(weights, days)` | minimum capacity | empty `weights`, a weight <= 0 or not whole, `days < 1` |
| `min_eating_speed(piles, h)` | minimum speed >= 1 | empty `piles`, a pile <= 0 or not whole, `h < length(piles)` |

## Usage
```r
source("load_all.R")
integer_sqrt(17)                            # 4
ship_within_days(c(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), 5)   # 15
min_eating_speed(c(3, 6, 7, 11), 8)         # 4
```

## Common mistakes
* Rounding `mid` down while setting `lo <- mid`: the window stops shrinking
  when `hi = lo + 1` and the loop never ends.
* A predicate that is not monotone: binary search then returns nonsense.
* Starting the capacity search at 1 instead of `max(weights)`: the greedy
  day count then "succeeds" with a ship that cannot carry the heaviest
  package (named regression `ship_capacity_lower_bound_below_heaviest_package`).
* Floating-point `ceiling(p / k)` on huge piles; the integer form is exact.
* `mid * mid` overflowing 64 bits near n = 2^53 in other languages (compare
  `mid <= n %/% mid` there); R doubles stay exact enough here.

## How to run
[`integer_sqrt.R`](integer_sqrt.R) ends with a demo that runs every part of this lesson (all the files above) on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/searching/binarysearchonanswer/integer_sqrt.R
```

## Related lessons
[binarysearch](../binarysearch/README.md) (the same loop on an array),
[ternarysearch](../ternarysearch/README.md).
