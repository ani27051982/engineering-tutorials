# Heap sort (`HeapSort`)

Turn the list into a binary **max-heap** (every parent ≥ its children, stored in the array
itself: children of `i` are `2i + 1` and `2i + 2`), then repeatedly move the maximum to the end.

## How it works
1. **Build the heap bottom-up**: for `i = n/2 - 1` down to `0`, sift `a[i]` down until it is
   larger than both children. Leaves are already heaps. This phase is O(n), not O(n log n),
   because most nodes are near the bottom and sift only a little.
2. **Extract**: swap the root (the maximum) with the last element of the heap, shrink the heap by
   one, and sift the new root down. Repeat until the heap has one element.

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n log n) | O(n log n) | O(n log n) | O(1) | no |

## When to use it
- You need a guaranteed O(n log n) **and** O(1) extra memory (embedded systems, introsort's
  fallback when quick sort recurses too deep).
- In practice it is slower than quick sort and merge sort because heap accesses jump around
  memory (poor cache locality), and it is not stable.

## Usage
```java
import algorithms.sorting.heapsort.HeapSort;

List<Integer> sorted = HeapSort.heapSort(List.of(5, 2, 9, 1)); // [1, 2, 5, 9]
```
`heapSort(List<T>)` returns a **new** list and never modifies its input.

## Common mistakes
- Building the heap top-down with sift-up (O(n log n)) when bottom-up sift-down is O(n).
- Off-by-one child indices: with 0-based arrays the children are `2i + 1` and `2i + 2`, not `2i`
  and `2i + 1`.
- Sifting within the whole array instead of the shrinking heap prefix, which pulls already
  placed maxima back into the heap.

## How to run
`HeapSort` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.sorting.heapsort.HeapSort
# or, without make:
mvn -q compile && java -cp target/classes algorithms.sorting.heapsort.HeapSort
```
