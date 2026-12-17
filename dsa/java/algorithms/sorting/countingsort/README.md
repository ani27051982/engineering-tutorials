# Counting sort (`CountingSort`)

Sorts by **integer keys from a small range** without comparing elements: count how often each
key occurs, turn the counts into positions, and place every element directly in its slot.

## How it works
1. Find `min` and `max` of the keys; `k = max - min + 1` is the key range. Offsetting by `min`
   makes negative keys work.
2. `counts[key - min]++` for every element.
3. **Prefix sums:** `counts[i] += counts[i - 1]`. Now `counts[i]` is one past the last output
   slot for key `min + i`.
4. Walk the input **right to left**: `counts[key - min]--`, then put the element at that index.
   The last element with a key takes the last slot of that key, so equal keys keep their input
   order: the sort is **stable**.

Example, keys `[2, 0, 2, 1]`: counts `[1, 1, 2]` → prefix `[1, 2, 4]` → walking right to left
places `1` at 1, the second `2` at 3, `0` at 0, the first `2` at 2.

## Complexity
| Time | Extra space | Stable |
|---|---|---|
| O(n + k), k = max − min + 1 | O(n + k) | yes |

## When to use it
- Many elements with keys in a small range: grades 0..100, ages, bytes, dice rolls.
- As the per-digit pass of [radix sort](../radixsort/README.md), which needs a stable step.
- **Not** when the range is huge compared to n: sorting `[0, 10^9]` allocates a billion counters.
  This implementation throws `IllegalArgumentException` when `k` does not fit in a Java array.

## Usage
```java
import algorithms.sorting.countingsort.CountingSort;

CountingSort.countingSort(List.of(4, -2, 4, 0));                 // [-2, 0, 4, 4]
CountingSort.countingSortByKey(people, Person::age);              // stable by age
```
`countingSortByKey(List<T>, ToIntFunction<T>)` sorts any objects by an integer key (the stable
version used by the regression fixtures); `countingSort(List<Integer>)` sorts integers.

## Common mistakes
- Placing left to right with **end** positions: equal keys come out reversed (unstable). Either
  go right to left with end positions, or left to right with start positions.
- Forgetting the `min` offset: negative keys index out of bounds.
- Computing `max - min` in `int` for keys of opposite sign: it overflows. Use `long`.

## How to run
`CountingSort` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.sorting.countingsort.CountingSort
# or, without make:
mvn -q compile && java -cp target/classes algorithms.sorting.countingsort.CountingSort
```

## Related lessons
[radixsort](../radixsort/README.md), [bucketsort](../bucketsort/README.md),
[mergesort](../mergesort/README.md) (stable comparison sort).
