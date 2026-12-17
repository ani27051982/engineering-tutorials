# Counting sort

## What it is
A non-comparison sort for **integer keys**: count how often each key occurs,
turn the counts into output positions, then place every element. Returns a
**new** list; the input is never mutated.

```python
counting_sort(items: Sequence[int]) -> list[int]
counting_sort(items: Sequence[T], *, key: Callable[[T], int]) -> list[T]   # stable, by key
```

## How it works
1. Find `low = min(keys)` and `high = max(keys)`.
2. Allocate `counts` of size `k = high - low + 1`; key `x` is counted at
   `counts[x - low]` (the offset handles negative numbers).
3. One pass over the input increments the counts.
4. **Prefix sums**: `counts[i] += counts[i - 1]`. Now `counts[i]` is one past
   the last output slot that key `low + i` will occupy.
5. Walk the input **from right to left**: decrement the element's slot and
   write the element there. The last of several equal keys takes the last
   slot, so equal keys end up in input order: the sort is **stable**.

Because no two elements are ever compared, the Ω(n log n) lower bound for
comparison sorts does not apply. Because whole elements are placed (not just
keys re-emitted), the same code sorts records by an integer field, which is
exactly the per-digit step that radix sort needs.

## Complexity
| Time | Extra space | Stable |
|---|---|---|
| O(n + k) | O(n + k) | yes |

`k = max - min + 1`.

## When to use it
* Integers (or keys mappable to integers) from a small range: ages, grades, bytes.
* As the per-digit step inside radix sort.
* Not for floats, strings, or a huge range such as `[0, 10**9]` (memory explodes;
  the shared `wide_range_cases` fixtures deliberately skip counting sort).

## Usage
```python
from algorithms.sorting.countingsort import counting_sort

assert counting_sort([3, -1, 2, -1, 0]) == [-1, -1, 0, 2, 3]
assert counting_sort([]) == []
assert counting_sort([[2, "b"], [0, "x"], [2, "a"]], key=lambda r: r[0]) == [[0, "x"], [2, "b"], [2, "a"]]
```

## Common mistakes
* Assuming values start at 0: negative numbers index from the end of a Python list.
* Calling `min`/`max` on an empty input (`ValueError`): return `[]` first.
* Placing left to right with the *end* positions from the prefix sums: equal keys
  come out reversed (unstable). Walk right to left, or use start positions.
* Using it when `k` is much larger than `n`: O(k) work and memory dominates.

## How to run
Run the demo in `main()` at the end of `counting_sort.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.sorting.countingsort.counting_sort
```

## Related lessons
[radixsort](../radixsort/README.md) (counting sort per digit), [bucketsort](../bucketsort/README.md).
