# Linear search (`LinearSearch`)

Look at every element from left to right until one equals the target. The only search that
works on **unsorted** data without any preprocessing.

## How it works
1. For `i = 0 .. n-1`: if `items[i]` equals `target`, return `i`.
2. If the loop ends, return `-1`.

Equality is `Objects.equals`, so `null` elements and targets are handled.

## Complexity
| Best | Average | Worst | Space |
|---|---|---|---|
| O(1) (first element) | O(n) | O(n) | O(1) |

## When to use it
- Unsorted data that is searched once or rarely (sorting first costs O(n log n)).
- Tiny lists, where it is often faster than anything clever.
- Many searches on the same data: sort once and use binary search, or build a hash set.

## Usage
```java
import algorithms.searching.linearsearch.LinearSearch;

LinearSearch.linearSearch(List.of(9, 2, 7, 2), 2); // 1 (the first match)
LinearSearch.linearSearch(List.of(9, 2, 7, 2), 5); // -1
```

## Common mistakes
- Comparing objects with `==` (identity) instead of `equals`.
- Returning the last match instead of the first by not stopping early.
- Searching the same unsorted list in a loop: O(n²) overall where a hash set is O(n).

## How to run
`LinearSearch` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.searching.linearsearch.LinearSearch
# or, without make:
mvn -q compile && java -cp target/classes algorithms.searching.linearsearch.LinearSearch
```
