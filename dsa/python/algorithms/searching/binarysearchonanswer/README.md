# Binary search on the answer

## What it is
Binary search over the range of **possible answers** instead of over an array.
It works whenever a yes/no predicate on candidate answers is monotone
(no, no, ..., no, yes, yes, ... or the reverse).

```python
integer_sqrt(n: int) -> int                                   # floor(sqrt(n)), ValueError if n < 0
ship_within_days(weights: Sequence[int], days: int) -> int    # least capacity, packages in order
min_eating_speed(piles: Sequence[int], h: int) -> int         # least speed k ("Koko")
```

## How it works (integer square root)
1. The predicate `x * x <= n` is true for `x = 0` and false for `x = n + 1`, and
   it flips exactly once. The answer is the last `x` where it is true.
2. Keep `lo` (predicate true) and `hi` (predicate false): start with `lo = 0`, `hi = n + 1`.
3. While `hi - lo > 1`: test `mid = (lo + hi) // 2`; if `mid <= n // mid` (same as
   `mid * mid <= n`, but cannot overflow 64-bit integers) move `lo = mid`, else
   `hi = mid`. The invariant `lo² <= n < hi²` holds throughout.
4. Return `lo`.

## Two more examples, one template
**Ship within D days.** Packages must ship in order; each day carries a
contiguous run of total weight ≤ capacity. For a capacity, a greedy pass counts
the days ("start a new day when the next package does not fit"). More capacity
never needs more days, so search the **first** feasible capacity in
`[max(weights), sum(weights)]`: below the heaviest package nothing works, at the
total one day suffices.

**Koko eating bananas.** At speed `k` a pile `p` takes `ceil(p / k) = (p + k - 1) // k`
hours. Faster never takes longer, so search the first `k` in `[1, max(piles)]`
with total hours ≤ `h`.

Both use the "first true" loop: `while lo < hi: mid = (lo + hi) // 2; if ok(mid): hi = mid else: lo = mid + 1`.

## Complexity
| Function | Time | Extra space |
|---|---|---|
| `integer_sqrt` | O(log n) | O(1) |
| `ship_within_days` | O(n log(sum of weights)) | O(1) |
| `min_eating_speed` | O(n log(max pile)) | O(1) |

## When to use it
* The answer is a number in a known range and you can cheaply check "is `x` enough?".
* Floating-point `math.sqrt` would lose precision (above 2^53). In real code use `math.isqrt`.

## Usage
```python
from algorithms.searching.binarysearchonanswer import integer_sqrt, min_eating_speed, ship_within_days

assert integer_sqrt(99) == 9
assert integer_sqrt(10**12) == 10**6
assert ship_within_days([1, 2, 3, 4, 5, 6, 7, 8, 9, 10], 5) == 15
assert min_eating_speed([3, 6, 7, 11], 8) == 4
```

## Common mistakes
* A predicate that is not monotone: binary search then returns garbage.
* Mixing up "last true" and "first false" (off by one).
* `int(math.sqrt(n))` for large `n`: rounding error gives the wrong answer.
* `mid * mid` in 64-bit arithmetic when `hi` starts at `n + 1` (overflow near 2^53).
* Starting the ship search at 1 instead of `max(weights)`: the greedy count then
  "fits" a package that is heavier than the ship.
* `math.ceil(p / k)` on huge piles: float rounding; use `(p + k - 1) // k`.
* An infinite loop from `lo = mid` when the loop condition is `lo < hi` instead of `hi - lo > 1`.

## How to run
Run the demo in `main()` at the end of `binary_search_on_answer.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.searching.binarysearchonanswer.binary_search_on_answer
```

## Related lessons
[binarysearch](../binarysearch/README.md), [ternarysearch](../ternarysearch/README.md).
