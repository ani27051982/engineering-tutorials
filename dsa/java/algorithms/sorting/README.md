# Sorting (`Sorting`)

Four comparison sorts behind one shape of API: each takes a `List<T>` of `Comparable` values and
returns a **new** ascending list. The input is never modified.

## When to use which
| Algorithm | Best | Average | Worst | Extra space | Stable | Use it for |
|---|---|---|---|---|---|---|
| `insertionSort` | O(n) | O(n²) | O(n²) | O(1) | yes | tiny or nearly sorted inputs |
| `mergeSort` | O(n log n) | O(n log n) | O(n log n) | O(n) | yes | guaranteed time, stability (objects) |
| `quickSort` | O(n) | O(n log n) | O(n²) | O(log n) | no | fast in-memory sorting of primitives |
| `heapSort` | O(n log n) | O(n log n) | O(n log n) | O(1) | no | guaranteed time with no extra memory |

(Extra space ignores the defensive copy each method makes.) Java's own `List.sort` is a merge
sort variant (TimSort) for objects; `Arrays.sort(int[])` is a dual-pivot quick sort.

**Stable** means equal elements keep their original relative order, which matters when you sort
records by one key after another.

## How this quick sort stays safe
- **Median-of-three pivot** (first, middle, last) avoids the O(n²) behaviour of a first-element
  pivot on sorted or reversed input.
- **Three-way partition** (`< pivot | == pivot | > pivot`) makes inputs with many duplicates
  linear instead of quadratic.
- **Recurse on the smaller side, loop on the larger**: the recursive call always gets at most
  half of the range, so the call stack is O(log n) deep. The regression suite sorts 100,000
  sorted elements to guard this.

## API
```java
static <T extends Comparable<? super T>> List<T> insertionSort(List<T> input)
static <T extends Comparable<? super T>> List<T> mergeSort(List<T> input)
static <T extends Comparable<? super T>> List<T> quickSort(List<T> input)
static <T extends Comparable<? super T>> List<T> heapSort(List<T> input)
```
Elements must be non-null.

## Usage
```java
List<Integer> data = List.of(5, 2, 9, 1);
List<Integer> sorted = Sorting.mergeSort(data); // [1, 2, 5, 9]; data is unchanged
```

## Common mistakes
- Sorting the caller's list in place when the contract says "return a new list".
- Using `<` instead of `<=` when merging (loses stability).
- `(lo + hi) / 2` overflowing for very large indices; write `lo + (hi - lo) / 2`.
- Advancing `i` after swapping with `gt` in the three-way partition (the swapped-in element has
  not been examined yet).
