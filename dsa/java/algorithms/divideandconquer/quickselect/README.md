# Quickselect (`QuickSelect`)

Finds the **k-th smallest** value (k is 1-based: `k = 1` is the minimum, `k = n` the maximum)
without sorting the whole list. Duplicates count separately, so the answer always equals
`sorted(items)[k - 1]`.

## How it works
1. Copy the input; the target index is `k - 1`; the active range is `[lo, hi] = [0, n-1]`.
2. Partition the range (Lomuto, pivot = last element): move every value `< pivot` to the front,
   then swap the pivot into position `p`. Now everything left of `p` is smaller and everything
   right of it is `>=`, so `p` is the pivot's final sorted position.
3. If `p` is the target, return it. If the target is to the right, continue with `[p+1, hi]`,
   otherwise with `[lo, p-1]`. Only **one** side is kept, unlike quicksort.

Each round fixes the pivot in place and shrinks the range, so even all-equal input finishes.

## Complexity
| Case | Time | Space |
|---|---|---|
| average | O(n) (n + n/2 + n/4 + … ≈ 2n) | O(n) copy, O(1) besides it |
| worst (sorted input with a last-element pivot) | O(n²) | |

A random pivot makes the worst case very unlikely; the median-of-medians pivot guarantees O(n).

## When to use it
- Median, percentiles, "k largest" when you need just one rank and the data fits in memory.
- For the k smallest values in order use a heap (O(n log k)); for many different ranks on the
  same data, sort once; for a stream use a heap.

## Usage
```java
import algorithms.divideandconquer.quickselect.QuickSelect;

QuickSelect.quickselect(new int[] {3, 2, 1, 5, 6, 4}, 2); // 2 (second smallest)
QuickSelect.quickselect(new int[] {7, 7, 7}, 3);          // 7
```
`k < 1` or `k > n` (so any `k` on an empty array) throws `IllegalArgumentException`.

## Common mistakes
- Treating `k` as 0-based.
- Recursing into both sides (that is quicksort, O(n log n)).
- A Hoare-style partition that does not move on all-equal input, looping forever.
- Partitioning the caller's array in place.

## How to run
`QuickSelect` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.divideandconquer.quickselect.QuickSelect
# or, without make:
mvn -q compile && java -cp target/classes algorithms.divideandconquer.quickselect.QuickSelect
```

## Related lessons
- [sorting/quicksort](../../sorting/quicksort/README.md): the same idea, but it sorts both
  sides (that lesson uses a median-of-three pivot and a three-way partition).
- [mergesort](../mergesort/README.md): the other half of the divide-and-conquer pair.
