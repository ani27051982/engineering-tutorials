# Exponential search (`ExponentialSearch`)

Also called galloping or doubling search: probe indices 1, 2, 4, 8, ... until the probed value is
no longer smaller than the target, then binary search inside the last doubling interval. It
returns the **leftmost** index of the target, or `-1`.

## How it works
1. Empty list → `-1`.
2. `bound = 1`; while `bound < n` and `items[bound] < target`: `bound *= 2` (in `long`, so it
   cannot overflow).
3. Now everything before `bound / 2` is smaller than the target, and either `bound >= n` or
   `items[bound] >= target`. So the leftmost occurrence, if any, is in
   `[bound / 2, min(bound, n - 1)]`.
4. Run a lower bound on that range (this lesson reuses `BinarySearch.lowerBound` on a `subList`
   view, which copies nothing) and check that the found index holds the target.

## Complexity
| Time | Space |
|---|---|
| O(log i), where i is the position of the answer (≤ O(log n)) | O(1) |

## When to use it
- The target is probably **near the front** (e.g. merging a short list into a long one).
- The list is unbounded or its length is unknown (a stream, an infinite sorted function): the
  doubling phase finds a finite range first.
- Timsort's galloping mode uses exactly this to merge runs of very different lengths.

## Usage
```java
import algorithms.searching.exponentialsearch.ExponentialSearch;

ExponentialSearch.exponentialSearch(List.of(2, 3, 4, 10, 40), 10); // 3
```
Works on any `Comparable`; the list must be ascending.

## Common mistakes
- Starting with `bound = 0`: `0 * 2` never grows.
- Searching `[bound, ...]` instead of `[bound / 2, ...]`: index 0, or the leftmost copy just
  before `bound`, is skipped.
- Forgetting `min(bound, n - 1)`: the final range runs past the end of the list.

## How to run
`ExponentialSearch` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.searching.exponentialsearch.ExponentialSearch
# or, without make:
mvn -q compile && java -cp target/classes algorithms.searching.exponentialsearch.ExponentialSearch
```

## Related lessons
[binarysearch](../binarysearch/README.md) (the second phase),
[jumpsearch](../jumpsearch/README.md), [timsort](../../sorting/timsort/README.md).
