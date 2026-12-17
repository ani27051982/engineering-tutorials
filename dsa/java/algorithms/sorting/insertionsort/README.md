# Insertion sort (`InsertionSort`)

Sorts by growing a sorted prefix: take the next element and slide it left until it sits after
everything that is not larger than it. It is how most people sort a hand of cards.

## How it works
1. Treat `a[0]` as a sorted prefix of length 1.
2. For `i = 1 .. n-1`, remember `current = a[i]`.
3. Walk `j` left from `i - 1` while `a[j] > current`, shifting each such element one slot right.
4. Drop `current` into the gap at `j + 1`. Now `a[0..i]` is sorted.

The comparison is strict (`>`), so equal elements never jump over each other: the sort is
**stable**.

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n) (already sorted) | O(n²) | O(n²) (reversed) | O(1) | yes |

The work is proportional to n plus the number of *inversions* (pairs out of order), so nearly
sorted input is close to linear.

## When to use it
- Tiny inputs (a few dozen elements): low overhead beats asymptotics. Library sorts (TimSort,
  introsort) switch to insertion sort for short runs.
- Nearly sorted data, or data that arrives one element at a time and must stay sorted.
- Not for large random data: use merge sort, quick sort or heap sort.

## Usage
```java
import algorithms.sorting.insertionsort.InsertionSort;

List<Integer> sorted = InsertionSort.insertionSort(List.of(5, 2, 9, 1)); // [1, 2, 5, 9]
```
`insertionSort(List<T>)` takes `T extends Comparable<? super T>`, returns a **new** list and
never modifies its input. Elements must be non-null.

## Common mistakes
- Using `>=` instead of `>` in the inner loop: still sorted, but no longer stable.
- Swapping at every step instead of shifting and writing once (correct, but three times the writes).
- Forgetting the `j >= 0` bound and running off the front of the array.

## How to run
`InsertionSort` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.sorting.insertionsort.InsertionSort
# or, without make:
mvn -q compile && java -cp target/classes algorithms.sorting.insertionsort.InsertionSort
```
