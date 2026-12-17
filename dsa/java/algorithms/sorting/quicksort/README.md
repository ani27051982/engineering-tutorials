# Quick sort (`QuickSort`)

Pick a pivot, partition the list into "smaller than", "equal to" and "larger than" the pivot,
then sort the outer parts. Usually the fastest comparison sort in practice, but only if you
defend against its worst case.

## How it works
1. Choose the pivot as the **median of three** (first, middle and last element). On sorted or
   reversed input this is the true middle value, where "take the first element" would be the
   worst possible choice.
2. **Three-way partition** (Dutch national flag) with three indices `lt`, `i`, `gt`:
   `a[lo..lt-1] < pivot`, `a[lt..i-1] == pivot`, `a[gt+1..hi] > pivot`, `a[i..gt]` not yet seen.
   Elements equal to the pivot end up in the middle and are never touched again, so many
   duplicates cost O(n), not O(n²).
3. **Recurse on the smaller side and loop on the larger one.** The recursive call gets at most
   half the range, so the call stack is O(log n) deep even with bad pivots.

## Complexity
| Best | Average | Worst | Extra space (stack) | Stable |
|---|---|---|---|---|
| O(n) (all equal) | O(n log n) | O(n²) | O(log n) | no |

The worst case needs consistently bad pivots; median-of-three makes that unlikely on real data
(randomised pivots make it unlikely on *any* data).

## When to use it
- General in-memory sorting where stability does not matter; `Arrays.sort(int[])` is a
  dual-pivot quick sort.
- When you need a guaranteed bound, prefer merge sort or heap sort (or introsort, which falls
  back to heap sort).

## Usage
```java
import algorithms.sorting.quicksort.QuickSort;

List<String> sorted = QuickSort.quickSort(List.of("pear", "apple", "kiwi")); // [apple, kiwi, pear]
```
`quickSort(List<T>)` returns a **new** list and never modifies its input.

## Common mistakes
- First- or last-element pivot: O(n²) time and a stack overflow on already sorted input. The
  regression suite sorts 100,000 sorted elements to guard against this.
- Recursing on both sides: O(n) stack depth in the worst case.
- Two-way partitioning with many equal keys: quadratic on "all elements equal".
- Advancing `i` after swapping with `gt`: the swapped-in element has not been examined yet.

## How to run
`QuickSort` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.sorting.quicksort.QuickSort
# or, without make:
mvn -q compile && java -cp target/classes algorithms.sorting.quicksort.QuickSort
```
