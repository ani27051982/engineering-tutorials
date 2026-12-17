# Interpolation search (`InterpolationSearch`)

Binary search always probes the middle. Interpolation search probes where the target **should
be** if the values grew linearly between the ends of the range, like opening a phone book near
the back for "Williams". It returns the **leftmost** index of the target, or `-1`.

## How it works
1. `lo = 0`, `hi = n - 1`.
2. While `lo <= hi` and `items[lo] <= target <= items[hi]`:
   - If `items[hi] == items[lo]`, the whole range equals the target: probe `pos = lo` (this also
     avoids dividing by zero).
   - Otherwise `pos = lo + (target - items[lo]) * (hi - lo) / (items[hi] - items[lo])`. The
     numerator is ≥ 0 and the denominator > 0, so the integer division is a floor and `pos` is
     in `[lo, hi]`. The product is computed in `long`.
   - Hit: step left while `items[pos - 1] == target`, return `pos`.
   - `items[pos] < target`: `lo = pos + 1`; else `hi = pos - 1`.
3. Leaving the loop means the target is absent: `-1`.

## Complexity
| Expected (uniform values) | Worst | Space |
|---|---|---|
| O(log log n) | O(n) (e.g. exponentially growing values, or the leftmost walk over many duplicates) | O(1) |

## When to use it
- Large, sorted, **evenly distributed** numeric keys (sequential IDs with few gaps, uniformly
  random keys): it needs very few probes.
- **Not** for skewed data, where each probe may only discard one element; binary search's
  O(log n) guarantee is then far better. It also needs arithmetic on keys, so it works on numbers
  only (this lesson takes `List<Integer>`).

## Usage
```java
import algorithms.searching.interpolationsearch.InterpolationSearch;

InterpolationSearch.interpolationSearch(List.of(10, 20, 30, 40, 50), 40); // 3
InterpolationSearch.interpolationSearch(List.of(5, 5, 5), 5);             // 0
```

## Common mistakes
- Dividing by `items[hi] - items[lo]` when it is 0 (all-equal range): `ArithmeticException`.
- Computing `(target - lo value) * (hi - lo)` in `int`: overflows for large values.
- Dropping the `items[lo] <= target <= items[hi]` guard: the probe can land outside the range.

## How to run
`InterpolationSearch` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.searching.interpolationsearch.InterpolationSearch
# or, without make:
mvn -q compile && java -cp target/classes algorithms.searching.interpolationsearch.InterpolationSearch
```

## Related lessons
[binarysearch](../binarysearch/README.md), [jumpsearch](../jumpsearch/README.md),
[exponentialsearch](../exponentialsearch/README.md).
