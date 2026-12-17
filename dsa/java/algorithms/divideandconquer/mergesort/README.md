# Merge sort, counting inversions (`MergeSortInversions`)

Merge sort seen as the model divide-and-conquer algorithm, extended to count **inversions**:
pairs `i < j` with `items[i] > items[j]`. The inversion count measures how far a list is from
sorted (0 for sorted, `n(n-1)/2` for reversed) and is the number of swaps bubble sort or
insertion sort would make.

## How it works
1. **Divide**: split the list in two halves.
2. **Conquer**: recursively sort each half and count the inversions inside it.
3. **Combine**: merge the halves. When the merge takes `right[j]` while `left[i..]` is still
   waiting, every remaining left value is greater than `right[j]` and was before it, so add
   `len(left) - i` inversions in one step.
4. On a tie take the **left** value first: equal values are not inversions (and this keeps the
   sort stable).

Example: `[2, 4, 1, 3, 5]` → halves `[2, 4]` and `[1, 3, 5]`; taking `1` adds 2 (`2` and `4`),
taking `3` adds 1 (`4`): 3 inversions.

## Complexity
| Time | Space |
|---|---|
| O(n log n) (T(n) = 2T(n/2) + O(n)) | O(n) merge buffer |

## When to use it
- Counting inversions: ranking similarity (Kendall tau distance), "how many pairs are out of
  order", the parity of a permutation.
- The pattern "count pairs across the split during the merge" also solves
  count-of-smaller-numbers-after-self and reverse pairs.
- Plain sorting: see [sorting/mergesort](../../sorting/mergesort/README.md).

## Usage
```java
import algorithms.divideandconquer.mergesort.MergeSortInversions;

var r = MergeSortInversions.mergeSortCountInversions(new int[] {2, 4, 1, 3, 5});
r.sorted();     // [1, 2, 3, 4, 5]
r.inversions(); // 3
MergeSortInversions.mergeSortCountInversions(new int[] {2, 2, 2, 2}).inversions(); // 0
```
There are no error cases; the input is not modified.

## Common mistakes
- `<` instead of `<=` in the merge, which counts equal pairs as inversions.
- Adding 1 instead of `len(left) - i` when a right value is taken.
- Counting in an `int`: a reversed list of 100,000 values has ~5·10⁹ inversions.

## How to run
`MergeSortInversions` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.divideandconquer.mergesort.MergeSortInversions
# or, without make:
mvn -q compile && java -cp target/classes algorithms.divideandconquer.mergesort.MergeSortInversions
```

## Related lessons
- [sorting/mergesort](../../sorting/mergesort/README.md): the same algorithm as a stable sort.
- [quickselect](../quickselect/README.md): divide and conquer that recurses into one side only.
