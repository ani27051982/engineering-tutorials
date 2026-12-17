# Bucket sort

## What it is
Scatter the elements into `n` equal-width buckets over `[min, max]`, sort each
bucket (insertion sort), concatenate. For integer keys here. Returns a **new** list.

```python
bucket_sort(items: Sequence[int]) -> list[int]
bucket_sort(items: Sequence[T], *, key: Callable[[T], int]) -> list[T]   # stable, by key
```

## How it works
1. `n = len(items)` buckets, `low = min`, `width = max - min + 1` (number of possible keys).
2. Element `x` goes to bucket `(key(x) - low) * n // width`. Since
   `key(x) - low <= width - 1`, the index is always in `[0, n - 1]`.
3. Elements are appended in input order; each bucket is insertion-sorted.
4. The mapping is monotone (a bigger key never goes to an earlier bucket), so
   concatenating the buckets in order gives a sorted list.

Both the distribution and insertion sort keep equal keys in input order, so
this bucket sort is **stable**.

## Complexity
| Expected (uniform keys) | Worst (all in one bucket) | Extra space | Stable |
|---|---|---|---|
| O(n) | O(n²) | O(n) | yes |

## When to use it
* Keys spread roughly uniformly over a known range (hash values, random IDs,
  floats in [0, 1) in the textbook version).
* Not for skewed data: one fat bucket turns it into insertion sort.

## Usage
```python
from algorithms.sorting.bucketsort import bucket_sort

assert bucket_sort([10, 0, 10, 5]) == [0, 5, 10, 10]
assert bucket_sort([[3, "b"], [1, "x"], [3, "a"]], key=lambda r: r[0]) == [[1, "x"], [3, "b"], [3, "a"]]
```

## Common mistakes
* Dividing by `max - min` instead of `max - min + 1`: the maximum maps to bucket
  `n`, which does not exist (index error), or to a wrong bucket after clamping.
* Computing `(key - min) * n` in 32-bit arithmetic: with keys up to 10⁹ it overflows.
* Using floating-point bucket indices: rounding can put an element in the wrong bucket.

## How to run
Run the demo in `main()` at the end of `bucket_sort.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.sorting.bucketsort.bucket_sort
```

## Related lessons
[insertionsort](../insertionsort/README.md) (sorts each bucket), [radixsort](../radixsort/README.md), [countingsort](../countingsort/README.md).
