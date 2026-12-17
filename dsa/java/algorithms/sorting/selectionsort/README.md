# Selection sort (`SelectionSort`)

Repeatedly **select** the smallest element of the unsorted suffix and swap it to the front of
that suffix. It always does about n²/2 comparisons, but at most n − 1 swaps.

## How it works
1. For `i = 0 .. n - 2`: find `min`, the index of the smallest element in `a[i..n-1]` (the first
   one on ties, using `<`).
2. Swap `a[i]` and `a[min]`.
3. Invariant: `a[0..i]` holds the `i + 1` smallest elements in order.

Why it is **not stable**: the swap can jump an element over its equals. `[2a, 2b, 1]`: the minimum
`1` is swapped with `2a`, giving `[1, 2b, 2a]`.

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n²) | O(n²) | O(n²) | O(1) | no |

## When to use it
- When **writes are expensive** compared to reads (e.g. flash memory): at most n − 1 swaps.
- Teaching the "find the minimum, then shrink the problem" pattern (heap sort is the same idea
  with a heap to find the minimum fast).
- Not otherwise: it does not even benefit from sorted input.

## Usage
```java
import algorithms.sorting.selectionsort.SelectionSort;

SelectionSort.selectionSort(List.of(64, 25, 12, 22, 11)); // [11, 12, 22, 25, 64]
```

## Common mistakes
- Expecting stability; use insertion sort or merge sort when equal keys must keep their order.
- Swapping inside the inner loop every time a smaller element appears (that is a different,
  worse algorithm); remember the index, swap once.

## How to run
`SelectionSort` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.sorting.selectionsort.SelectionSort
# or, without make:
mvn -q compile && java -cp target/classes algorithms.sorting.selectionsort.SelectionSort
```

## Related lessons
[heapsort](../heapsort/README.md) (selection with a heap), [bubblesort](../bubblesort/README.md),
[insertionsort](../insertionsort/README.md).
