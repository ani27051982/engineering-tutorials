# Pair sum (two pointers on a sorted array)

## What it is
In an **ascending** list, find indexes `i < j` with `a[i] + a[j] == target`.

```python
pair_sum(sorted_items: Sequence[int], target: int) -> list[int]   # [i, j] or []
```

## How it works
1. Start with `i = 0` (smallest) and `j = len - 1` (largest).
2. While `i < j`, compute `total = a[i] + a[j]`:
   * equal to `target`: return `[i, j]`;
   * too small: `a[i]` is too small even with the largest partner still in play,
     so it can be in no answer: `i += 1`;
   * too big: symmetrically `a[j]` is too big: `j -= 1`.
3. When the pointers meet, there is no pair: return `[]`.

This is exactly the loop of the shared reference, so when several pairs qualify
every language returns the same one.

## Complexity
O(n) time, O(1) space (versus O(n²) for checking every pair).

## When to use it
* Sorted input and a target sum or difference.
* As the inner loop of 3-sum (sort, fix one element, run pair sum on the rest).
* Unsorted input and one query: a hash set gives O(n) without sorting.

## Usage
```python
from algorithms.twopointers.pairsum import pair_sum

assert pair_sum([1, 2, 4, 7, 11, 15], 15) == [2, 4]   # 4 + 11
assert pair_sum([1, 2, 3], 7) == []
```

## Common mistakes
* Running it on unsorted input: the reasoning above no longer holds.
* `while i <= j`: pairs an element with itself.
* Returning values instead of indexes (the contract is indexes).

## How to run
Run the demo in `main()` at the end of `pair_sum.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.twopointers.pairsum.pair_sum
```
