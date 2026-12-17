# Subsets (`Subsets`)

Generates the power set (all `2^n` subsets) by backtracking, in pre-order of the recursion tree.

## How it works
```
go(start):
    record a copy of current          # every node is a subset, not just the leaves
    for i in start .. n-1:
        current.push(items[i])
        go(i + 1)                     # only later elements, so no subset repeats
        current.pop()
```
`[1, 2, 3]` gives `[], [1], [1, 2], [1, 2, 3], [1, 3], [2], [2, 3], [3]`: each subset lists
its elements in input order. Equal values are not merged; `[]` gives `[[]]`.

## Complexity
| Time | Space |
|---|---|
| O(n · 2^n) | O(n) recursion besides the output |

## When to use it
- Exhaustive search over choices of items for small `n` (≤ 20): brute-force knapsack, feature
  selection, test generators. Add pruning (stop when a partial sum is too big) to turn it into
  a real backtracking search ("combination sum").
- For subsets of a multiset without repeats, sort and skip `items[i] == items[i-1]` when `i > start`.
- [bitmasksubsets](../../bitmanipulation/bitmasksubsets/README.md) gives the same subsets in mask
  order without recursion.

## Usage
```java
import algorithms.backtracking.subsets.Subsets;

Subsets.subsets(new int[] {1, 2, 3}); // [[], [1], [1, 2], [1, 2, 3], [1, 3], [2], [2, 3], [3]]
```
There are no error cases.

## Common mistakes
- Emitting only at the leaves of an include/exclude tree: the right set, a different order.
- Recording `current` itself instead of a copy, so all results alias one list.
- Looping from 0 instead of `start`, which generates permutations of subsets.

## How to run
`Subsets` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.backtracking.subsets.Subsets
# or, without make:
mvn -q compile && java -cp target/classes algorithms.backtracking.subsets.Subsets
```

## Related lessons
- [bitmasksubsets](../../bitmanipulation/bitmasksubsets/README.md): the same set, mask order.
- [permutations](../permutations/README.md): order matters there, so every position is retried.
