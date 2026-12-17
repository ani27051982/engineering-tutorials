# Timsort (`TimSort`)

The sort behind Python's `sorted` and Java's `List.sort` for objects. Real data is often partly
sorted, so Timsort looks for **natural runs** (already ascending or descending stretches), makes
short runs longer with binary insertion sort, and merges runs in a balanced order. This lesson is
simplified: `MIN_RUN` is fixed at 32 and there is no galloping mode (a speed-up that never changes
the output).

## How it works
1. **Find a natural run** at the current position: the longest non-descending stretch
   (`a[i] <= a[i+1]`) or **strictly** descending stretch (`a[i] > a[i+1]`). A descending run is
   reversed in place. Only strictly descending runs qualify, because reversing `[5a, 5b]` would
   swap equal keys and break stability.
2. **Minimum run length:** if the run is shorter than `min(32, remaining)`, extend it with
   **binary insertion sort**; each new element goes after any equal keys (upper bound), again for
   stability.
3. **Merge runs from a stack.** Push `(start, length)`. With run lengths `..., W, Z, Y, X`
   (X on top) the stack must satisfy `Z > Y + X`, `W > Z + Y` and `Y > X`. While it does not,
   merge Y with the smaller of its neighbours (Z or X). Lengths then grow at least like Fibonacci
   numbers: the stack stays O(log n) deep and merges are between runs of similar size. The `W`
   check is the 2015 fix found by formal verification; the original rule only looked at the top
   three runs.
4. At the end, merge whatever is left on the stack. Every merge takes from the **left** run on
   ties, so the whole sort is **stable**.

## Complexity
| Best (sorted or reverse-sorted) | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n) | O(n log n) | O(n log n) | O(n) | yes |

## When to use it
- General-purpose sorting of objects, especially real-world data with existing order (logs by
  time, nearly sorted lists, concatenations of sorted lists).
- In production, call `List.sort` (Java) or `sorted` (Python): they are Timsort with galloping
  and a computed `MIN_RUN`.
- For primitives, Java uses dual-pivot quicksort instead (stability does not matter for `int`).

## Usage
```java
import algorithms.sorting.timsort.TimSort;

TimSort.timSort(List.of(1, 2, 3, 9, 8, 7, 4, 5)); // [1, 2, 3, 4, 5, 7, 8, 9]
```

## Common mistakes
- Reversing non-strictly descending runs (`>=`): equal keys swap and stability is lost.
- Binary insertion with a lower bound instead of an upper bound: equal keys are inserted before
  their earlier copies.
- Checking only the top three run lengths: the run stack can grow beyond its intended O(log n)
  bound (the bug that lived in Java and Python until 2015).
- Merging with `<` on the left run (taking from the right on ties).

## How to run
`TimSort` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.sorting.timsort.TimSort
# or, without make:
mvn -q compile && java -cp target/classes algorithms.sorting.timsort.TimSort
```

## Related lessons
[mergesort](../mergesort/README.md) (the merge step), [insertionsort](../insertionsort/README.md)
(short runs), [exponentialsearch](../../searching/exponentialsearch/README.md) (the idea behind
galloping).
