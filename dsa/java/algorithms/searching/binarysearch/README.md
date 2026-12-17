# Binary search (`BinarySearch`)

On **sorted** data, compare the target with the middle element and throw away the half that
cannot contain it. Each step halves the range: about 20 steps for a million elements.

This lesson has three functions, all built on one loop:

| Method | Returns |
|---|---|
| `lowerBound(sorted, target)` | first `i` with `sorted[i] >= target` (`size` if none): the insertion point |
| `binarySearch(sorted, target)` | the **leftmost** index of `target`, or `-1` |
| `searchRotated(rotated, target)` | index of `target` in a rotated sorted list of distinct values, or `-1` |

## How it works
The one loop to remember (`lowerBound`):
```
lo = 0, hi = n                 // invariant: a[0..lo) < target <= a[hi..n)
while lo < hi:
    mid = lo + (hi - lo) / 2
    if a[mid] < target: lo = mid + 1 else: hi = mid
return lo
```
1. The answer always lies in `[lo, hi]`; each step moves one end past `mid`, so the loop ends.
2. `binarySearch` is `lowerBound` plus one equality check, which is why it naturally returns the
   *leftmost* match among duplicates.
3. `searchRotated` (e.g. `[4, 5, 6, 7, 0, 1, 2]`): cutting at `mid` always leaves at least one
   sorted half. Check in O(1) whether the target lies inside that sorted half; keep it if so,
   otherwise keep the other half.

## Complexity
| Method | Time | Space |
|---|---|---|
| `lowerBound`, `binarySearch`, `searchRotated` | O(log n) | O(1) |

## When to use it
- Repeated lookups in sorted data, "where would this go?" questions, range queries and counting
  occurrences: `lowerBound(x + 1) - lowerBound(x)`.
- Not on unsorted data (no error, just wrong answers), and not on linked lists (no O(1)
  random access).

## Usage
```java
import algorithms.searching.binarysearch.BinarySearch;

List<Integer> xs = List.of(1, 2, 2, 2, 3);
BinarySearch.binarySearch(xs, 2);                         // 1 (leftmost)
BinarySearch.lowerBound(xs, 4);                           // 5 (append position)
BinarySearch.searchRotated(List.of(4, 5, 6, 0, 1), 0);    // 3
```

## Common mistakes
- Mixing half-open (`hi = n`) and closed (`hi = n - 1`) conventions in one loop: infinite loops
  or skipped elements.
- `(lo + hi) / 2` overflow (a real bug in `java.util.Arrays.binarySearch` for nine years).
- Returning the first match found instead of the leftmost one.
- Using `searchRotated` on data with duplicates: with `[1, 1, 1, 0, 1]` you cannot tell which
  half is sorted, and the O(log n) guarantee is lost.

## How to run
`BinarySearch` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.searching.binarysearch.BinarySearch
# or, without make:
mvn -q compile && java -cp target/classes algorithms.searching.binarysearch.BinarySearch
```
