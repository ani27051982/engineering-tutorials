# Bubble sort (`BubbleSort`)

Sweep over the list and swap every adjacent pair that is out of order. Each pass carries the
largest remaining element to the end ("bubbles it up"), so the sorted part grows from the right.
The simplest sort to explain, and almost never the right one to use.

## How it works
1. For `end = n - 1` down to `1`: walk `i = 0 .. end - 1` and swap `a[i]` and `a[i + 1]` when
   `a[i + 1] < a[i]` (**strictly** smaller, so equal elements never pass each other: stable).
2. Invariant: after a pass, `a[end..n-1]` holds the largest elements in their final order, so the
   next pass can stop one position earlier.
3. **Early exit:** if a whole pass made no swap, the list is sorted; stop. On sorted input this
   means exactly one O(n) pass.

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n) (sorted input) | O(n²) | O(n²) | O(1) | yes |

## When to use it
- Teaching: it shows swaps, passes, invariants and early exit in ten lines.
- Tiny or almost sorted lists where one or two passes finish the job.
- **Not** for real data: insertion sort does the same job with fewer writes, and any
  O(n log n) sort wins beyond a few dozen elements.

## Usage
```java
import algorithms.sorting.bubblesort.BubbleSort;

BubbleSort.bubbleSort(List.of(5, 1, 4, 2, 8)); // [1, 2, 4, 5, 8]
```
`bubbleSort(List<T>)` works on any `Comparable` and returns a **new** list.

## Common mistakes
- Forgetting the early exit: sorted input then still costs O(n²).
- Swapping on `<=`: equal elements trade places and the sort stops being stable.
- Running every pass over the whole list instead of shrinking `end`.

## How to run
`BubbleSort` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.sorting.bubblesort.BubbleSort
# or, without make:
mvn -q compile && java -cp target/classes algorithms.sorting.bubblesort.BubbleSort
```

## Related lessons
[insertionsort](../insertionsort/README.md) (the better quadratic sort),
[selectionsort](../selectionsort/README.md), [shellsort](../shellsort/README.md),
[timsort](../timsort/README.md).
