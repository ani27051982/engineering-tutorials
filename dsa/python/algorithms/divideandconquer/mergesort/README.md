# Merge sort, counting inversions

## What it is
The [sorting lesson's merge sort](../../sorting/mergesort/README.md) seen as a
divide-and-conquer *framework*: while merging, it also counts **inversions**, pairs
`i < j` with `items[i] > items[j]`. The count measures how unsorted a list is: 0 for
sorted input, `n(n-1)/2` for strictly decreasing input, and it equals the number of
swaps bubble sort or insertion sort would make.

```python
merge_sort_count_inversions(items: Sequence[int]) -> InversionCount
# {"sorted": [...], "inversions": int}
```

Equal values are **not** inversions. The input is not changed. No errors.

## How it works
1. **Divide**: split the list in half.
2. **Conquer**: sort and count each half recursively (inversions inside a half).
3. **Combine**: merge the sorted halves, counting the inversions that cross the split.
   * If `left[i] <= right[j]`, take `left[i]` (ties go left, so equal values are never counted).
   * Otherwise take `right[j]`: it is smaller than **every** remaining left value
     (`left` is sorted), so add `len(left) - i` at once.
4. Total = left count + right count + crossing count.

Example `[2, 4, 1, 3, 5]`: merging `[2, 4]` with `[1, 3, 5]`, taking 1 adds 2 (pairs 2>1,
4>1), taking 3 adds 1 (4>3): **3** inversions.

## Complexity
O(n log n) time (T(n) = 2T(n/2) + O(n)), O(n) extra space, O(log n) recursion depth.
Checking every pair would be O(n²).

## When to use it
* Similarity of two rankings (Kendall tau distance = inversions after relabelling).
* "How many swaps to sort?" for adjacent swaps.
* Any problem of the form "count pairs `i < j` with a condition on values" that can be
  checked on two sorted halves (e.g. count pairs with `a[i] > 2·a[j]`).
* A Fenwick tree over value ranks gives the same count in O(n log n) too.

## Usage
```python
from algorithms.divideandconquer.mergesort import merge_sort_count_inversions

assert merge_sort_count_inversions([2, 4, 1, 3, 5]) == {"sorted": [1, 2, 3, 4, 5], "inversions": 3}
assert merge_sort_count_inversions([2, 2, 2, 2])["inversions"] == 0
```

## Common mistakes
* `<` instead of `<=` in the merge: equal values are taken from the right and counted.
* Adding 1 instead of `len(left) - i` when taking from the right.
* Using a 32-bit counter: `n = 100000` reversed has about 5·10⁹ inversions.

## How to run
Run the demo in `main()` at the end of `merge_sort_count_inversions.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.divideandconquer.mergesort.merge_sort_count_inversions
```

## Related lessons
[Merge sort](../../sorting/mergesort/README.md), [quickselect](../quickselect/README.md),
[closest pair](../closestpair/README.md) (same split / solve / combine shape).
