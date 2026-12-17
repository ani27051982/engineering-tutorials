# Radix sort (LSD, base 10)

## What it is
A non-comparison sort for integer keys that sorts **digit by digit**, starting
with the least significant digit (LSD). Returns a **new** list.

```python
radix_sort(items: Sequence[int]) -> list[int]
radix_sort(items: Sequence[T], *, key: Callable[[T], int]) -> list[T]   # stable, by key
```

## How it works
1. **Shift** every key by the minimum: `shifted = key - min >= 0`. This handles
   negative numbers with one uniform loop. We move whole elements, so nothing
   has to be shifted back.
2. For `place = 1, 10, 100, ...`: put every element, in its current order, into
   one of 10 buckets by digit `shifted // place % 10`, then concatenate the buckets.
3. Stop once `place > max - min`; at least one pass always runs.

Why it works: after the pass for `place`, elements are sorted by their last
`log10(place) + 1` digits. The next pass sorts by the next digit, and because
it is **stable**, elements with the same new digit keep the order the earlier
digits gave them. Stability of each pass is the whole proof, and it also
makes radix sort itself stable.

## Complexity
| Time | Extra space | Stable |
|---|---|---|
| O(d · (n + 10)), d = digits of `max − min` | O(n) | yes |

Keys in [−10⁹, 10⁹] give `max − min` up to 2·10⁹: 10 passes, and in fixed-width
languages a 64-bit shifted key.

## When to use it
* Many integers (or fixed-length strings, IDs, dates) with a bounded number of
  digits: linear time, beats comparison sorts for large n.
* Not for floats or arbitrary objects, nor when d is large compared with log n.

## Usage
```python
from algorithms.sorting.radixsort import radix_sort

assert radix_sort([170, -45, 75, -90, 802, 24, 2, 66]) == [-90, -45, 2, 24, 66, 75, 170, 802]
assert radix_sort([[45, "b"], [-5, "x"], [45, "a"]], key=lambda r: r[0]) == [[-5, "x"], [45, "b"], [45, "a"]]
```

## Common mistakes
* Extracting digits of negative keys directly: `-45 % 10` is 5 in Python but −5
  in Java, C and Go, so the bucket index goes negative or wrong. Shift first.
* An unstable per-digit pass: the later passes then destroy the earlier ones.
* Stopping when `place > max` instead of `place > max - min` after shifting.
* 32-bit overflow of `key - min` for wide ranges.

## How to run
Run the demo in `main()` at the end of `radix_sort.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.sorting.radixsort.radix_sort
```

## Related lessons
[countingsort](../countingsort/README.md) (the stable distribution step), [bucketsort](../bucketsort/README.md).
