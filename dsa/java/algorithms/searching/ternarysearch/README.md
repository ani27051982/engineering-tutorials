# Ternary search (`TernarySearch`)

Finds the **peak** of a unimodal sequence: strictly increasing, then strictly decreasing. Compare
two interior points; the smaller one cannot be the peak, and neither can anything on its far side,
so a third of the range is discarded every step.

## How it works
1. Empty list → error (`NoSuchElementException`: there is no maximum).
2. `lo = 0`, `hi = n - 1`. While `hi - lo > 2`:
   - `m1 = lo + (hi - lo) / 3`, `m2 = hi - (hi - lo) / 3`.
   - `items[m1] < items[m2]`: `m1` is on the rising slope, so the peak is right of `m1`:
     `lo = m1 + 1`.
   - Otherwise `m2` is on the falling slope (with equality the peak lies strictly between them):
     `hi = m2 - 1`.
3. Scan the last (at most three) candidates and return the first index of the largest value.

The precondition allows either slope to be empty, so a strictly increasing or strictly decreasing
list works. **Plateaus** (equal neighbours) break it: the result is still deterministic but may
not be the maximum, e.g. `[0,0,0,0,0,0,0,9,0]` gives 0. Plateaus are not detected.

## Complexity
| Time | Space |
|---|---|
| O(log n) (log base 3/2) | O(1) |

## When to use it
- Maximising or minimising a **unimodal function**, especially over real numbers (best launch
  angle, the price that maximises revenue) where you cannot compare neighbours.
- On an integer array, binary search on the slope (`a[mid] < a[mid + 1]`) needs fewer
  comparisons; ternary search is the more general idea.

## Usage
```java
import algorithms.searching.ternarysearch.TernarySearch;

TernarySearch.ternarySearch(List.of(1, 3, 5, 7, 6, 2)); // 3
```

## Common mistakes
- Using it on data that is not strictly unimodal (plateaus, several peaks): the answer is
  meaningless.
- Moving `lo = m1` / `hi = m2` without the `+ 1` / `- 1` and looping forever on small ranges.
- Leaving the loop with two or three candidates left and returning `lo` without comparing them.

## How to run
`TernarySearch` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.searching.ternarysearch.TernarySearch
# or, without make:
mvn -q compile && java -cp target/classes algorithms.searching.ternarysearch.TernarySearch
```

## Related lessons
[binarysearch](../binarysearch/README.md), [binarysearchonanswer](../binarysearchonanswer/README.md).
