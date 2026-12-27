# Jump search (`JumpSearch`)

On sorted data, jump ahead in blocks of about √n elements until the block that can hold the
target is found, then scan that block from the left. It returns the **leftmost** index of the
target, or `-1`.

## How it works
1. `step = floor(sqrt(n))`, computed with integer arithmetic (at least 1 when `n >= 1`).
2. `prev = 0`, `end = step`. While `end < n` and the **last element of the block**
   `items[end - 1] < target`: the target and all its copies must be further right, so
   `prev = end`, `end += step`.
3. Scan `[prev, min(end, n))` left to right: return the first index equal to the target; stop
   with `-1` at the first element greater than the target.

Everything before `prev` is smaller than the target, so the first match in the scanned block is
the leftmost one overall.

## Complexity
| Time | Space |
|---|---|
| O(√n): at most √n jumps plus a scan of at most √n elements | O(1) |

## When to use it
- Storage where moving **backwards** is expensive but forward skips are cheap (tapes, singly
  linked blocks): jump search only steps back once.
- Otherwise binary search (O(log n)) is strictly better on random-access lists.

## Usage
```java
import algorithms.searching.jumpsearch.JumpSearch;

JumpSearch.jumpSearch(List.of(1, 3, 3, 3, 8, 13, 21), 3); // 1 (leftmost)
JumpSearch.jumpSearch(List.of(1, 3, 8), 4);               // -1
```
Works on any `Comparable`; the list must be ascending.

## Common mistakes
- Jumping while `items[end - 1] <= target`: with duplicates straddling a block boundary you skip
  past the leftmost copy.
- Using `Math.sqrt` and casting: fine for small n, but an exact integer root avoids rounding
  surprises and the step must never be 0.
- Scanning past the block end or past `n`.
- Keeping `end` in an `int`: on a list of close to 2³¹ elements the last `end += step` wraps to a
  negative index. This lesson uses a `long`, like the bound in exponential search.

## How to run
`JumpSearch` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.searching.jumpsearch.JumpSearch
# or, without make:
mvn -q compile && java -cp target/classes algorithms.searching.jumpsearch.JumpSearch
```

## Related lessons
[binarysearch](../binarysearch/README.md), [exponentialsearch](../exponentialsearch/README.md),
[linearsearch](../linearsearch/README.md).
