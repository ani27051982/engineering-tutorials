# Counting sort

## What it is
A non-comparison sort for **integers**: count how often each value occurs, then
write the values back in order. Returns a **new** list.

```python
counting_sort(items: Sequence[int]) -> list[int]
```

## How it works
1. Find `low = min(items)` and `high = max(items)`.
2. Allocate `counts` of size `k = high - low + 1`; value `x` is counted at
   `counts[x - low]` (the offset handles negative numbers).
3. One pass over the input increments the counts.
4. Walk `counts` from left to right and emit each value `count` times.

Because no two elements are ever compared, the Ω(n log n) lower bound for
comparison sorts does not apply.

## Complexity
| Time | Extra space | Stable |
|---|---|---|
| O(n + k) | O(k) | yes (as a key-only sort; the record-carrying version needs prefix sums) |

`k = max - min + 1`.

## When to use it
* Integers (or keys mappable to integers) from a small range: ages, grades, bytes.
* As the per-digit step inside radix sort.
* Not for floats, strings, or a huge range such as `[0, 10**9]` (memory explodes).

## Usage
```python
from algorithms.sorting.countingsort import counting_sort

assert counting_sort([3, -1, 2, -1, 0]) == [-1, -1, 0, 2, 3]
assert counting_sort([]) == []
```

## Common mistakes
* Assuming values start at 0: negative numbers index from the end of a Python list.
* Calling `min`/`max` on an empty input (`ValueError`): return `[]` first.
* Using it when `k` is much larger than `n`: O(k) work and memory dominates.
