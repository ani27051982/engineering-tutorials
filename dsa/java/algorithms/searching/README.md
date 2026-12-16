# Searching (`Searching`)

Linear search for unsorted data, and binary search with two variations for sorted data.

## When to use which
- **Linear search**: unsorted data, or tiny lists. O(n).
- **Binary search**: sorted data. Each step halves the range: O(log n) (20 steps for a million
  elements).
- **Lower bound**: "where would this value go?", range queries, counting occurrences
  (`lowerBound(x + 1) - lowerBound(x)`).
- **Binary search on the answer**: when a yes/no predicate flips once over a range of candidate
  answers (here: integer square root).

## Complexity
| Method | Time | Space |
|---|---|---|
| `linearSearch` | O(n) | O(1) |
| `binarySearch`, `lowerBound`, `searchRotated` | O(log n) | O(1) |
| `integerSquareRoot` | O(log n) | O(1) |

## API
| Method | Returns |
|---|---|
| `linearSearch(items, target)` | first index or `-1` |
| `binarySearch(sorted, target)` | **leftmost** index of `target` or `-1` |
| `lowerBound(sorted, target)` | first `i` with `sorted[i] >= target` (`size` if none) |
| `searchRotated(rotated, target)` | index in a rotated sorted list of distinct values, or `-1` |
| `integerSquareRoot(n)` | `floor(sqrt(n))`; `IllegalArgumentException` for `n < 0` |

## Usage
```java
List<Integer> xs = List.of(1, 2, 2, 2, 3);
Searching.binarySearch(xs, 2); // 1 (leftmost)
Searching.lowerBound(xs, 4);   // 5 (append position)
Searching.searchRotated(List.of(4, 5, 6, 0, 1), 0); // 3
```

## The one loop to remember
```
lo = 0, hi = n                 // invariant: a[0..lo) < target <= a[hi..n)
while lo < hi:
    mid = lo + (hi - lo) / 2
    if a[mid] < target: lo = mid + 1 else: hi = mid
return lo
```
`binarySearch` is just `lowerBound` plus one equality check, which is why it naturally returns
the leftmost match.

## Common mistakes
- Mixing half-open (`hi = n`) and closed (`hi = n - 1`) conventions in one loop, causing
  infinite loops or skipped elements.
- `(lo + hi) / 2` overflow (a real bug in the JDK for nine years).
- Returning the first match found instead of the leftmost one.
- Calling binary search on unsorted data: no error, just wrong answers.
