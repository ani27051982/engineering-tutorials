# Shell sort (`ShellSort`)

Insertion sort is fast on almost sorted data but moves elements one position at a time. Shell
sort first insertion-sorts elements that are `gap` apart for large gaps, moving far-away elements
in a few long jumps, then shrinks the gap until it is 1.

## How it works
1. Gaps: Shell's original sequence `n/2, n/4, ..., 1` (integer division).
2. For each gap, run a **gapped insertion sort**: for `i = gap .. n - 1`, shift `a[i]` left in
   steps of `gap` while the element `gap` positions earlier is larger. Afterwards every slice
   `a[r], a[r + gap], a[r + 2·gap], ...` is sorted ("gap-sorted").
3. The last gap is 1: a plain insertion sort, which guarantees a sorted result. The earlier gaps
   only make that last pass cheap.

Long jumps can move an element past an equal one, so the sort is **not stable**.

## Complexity
| Best | Worst (Shell's gaps) | Extra space | Stable |
|---|---|---|---|
| O(n log n) | O(n²) | O(1) | no |

Better gap sequences improve the worst case: Hibbard `2^k − 1` gives O(n^1.5), Ciura's
empirical `1, 4, 10, 23, 57, 132, 301, 701, ...` is about O(n^1.3) in practice. Any sequence
ending in 1 gives the same output.

## When to use it
- Medium-sized arrays in memory-constrained code (embedded systems, the `uClibc` `qsort`): no
  recursion, no extra memory, far faster than plain insertion sort.
- **Not** when stability is needed, or for large data where O(n log n) sorts are faster.

## Usage
```java
import algorithms.sorting.shellsort.ShellSort;

ShellSort.shellSort(List.of(23, 4, 42, 8, 15, 16)); // [4, 8, 15, 16, 23, 42]
```

## Common mistakes
- A gap sequence that does not end with 1: the result may not be fully sorted.
- Comparing with the neighbour at `j - 1` instead of `j - gap` inside the gapped pass.
- Expecting stability.

## How to run
`ShellSort` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.sorting.shellsort.ShellSort
# or, without make:
mvn -q compile && java -cp target/classes algorithms.sorting.shellsort.ShellSort
```

## Related lessons
[insertionsort](../insertionsort/README.md) (the gap = 1 case),
[bubblesort](../bubblesort/README.md), [quicksort](../quicksort/README.md).
