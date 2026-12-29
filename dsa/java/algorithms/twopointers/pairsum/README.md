# Pair sum (`PairSum`)

In an **ascending** list, find two positions `i < j` whose values add up to a target, using two
pointers that start at both ends and move toward each other.

## How it works
1. `i = 0`, `j = n - 1`.
2. While `i < j`: compute `sum = sorted[i] + sorted[j]` (in a `long`).
   - `sum == target`: return `[i, j]`.
   - `sum < target`: `sorted[i]` is too small to pair with anything at or left of `j`, so `i++`.
   - `sum > target`: `sorted[j]` is too big to pair with anything at or right of `i`, so `j--`.
3. If the pointers meet, return `[]`.

Each step discards one candidate that cannot be in any answer, so no valid pair is skipped.

## Complexity
| Time | Space |
|---|---|
| O(n) | O(1) |

## When to use it
- Sorted input and a pair (or, with an outer loop, a triple: [three sum](../threesum/README.md)) with a
  given sum.
- Unsorted input: a hash set gives O(n) without sorting; sorting first costs O(n log n).

## Usage
```java
import algorithms.twopointers.pairsum.PairSum;

PairSum.pairSum(List.of(1, 2, 4, 7, 11, 15), 15); // [2, 4] (4 + 11)
PairSum.pairSum(List.of(1, 2, 3), 7);             // []
```

## Common mistakes
- Using it on unsorted input: no error, just missed pairs.
- `sorted[i] + sorted[j]` overflowing `int` for large values; sum in a `long`.
- `while (i <= j)`: pairs an element with itself.

## How to run
`PairSum` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.twopointers.pairsum.PairSum
# or, without make:
mvn -q compile && java -cp target/classes algorithms.twopointers.pairsum.PairSum
```
