# Three sum

## What it is
Find every **distinct value triplet** `[a, b, c]` taken from three different positions
of a list with `a + b + c == target`. Each triplet is sorted, the list of triplets is
sorted, and no triplet appears twice.

```python
three_sum(nums: Sequence[int], target: int) -> list[list[int]]
```

Fewer than three numbers give `[]`. No errors. The input is not changed.

## How it works
1. Sort a copy of the numbers.
2. For each index `i` (the smallest member `a`), skip it if it equals the previous value:
   the same `a` would only find the same triplets again.
3. Find pairs in `i+1 .. n-1` that sum to `target - a` with two pointers
   (the [pair sum](../pairsum/README.md) lesson):
   * sum too small → `lo += 1`; too big → `hi -= 1`;
   * a hit → record `[a, values[lo], values[hi]]`, move `lo` past all copies of its value,
     and `hi -= 1`.

Example `[-1, 0, 1, 2, -1, -4]`, target 0 → sorted `[-4, -1, -1, 0, 1, 2]` →
`[[-1, -1, 2], [-1, 0, 1]]`.

## Complexity
O(n²) time (sort O(n log n), then n two-pointer scans of O(n)), O(n) space for the copy
(O(1) extra if sorting in place is allowed). Brute force is O(n³).

## When to use it
* "k numbers summing to a target" for small k: k-sum is O(n^(k-1)) with this pattern.
* Closest three sum, triangle counting, and similar "fix one, two-pointer the rest" problems.
* For the *count* of index triplets (duplicates included), a hash map approach is simpler.

## Usage
```python
from algorithms.twopointers.threesum import three_sum

assert three_sum([-1, 0, 1, 2, -1, -4], 0) == [[-1, -1, 2], [-1, 0, 1]]
assert three_sum([0, 0, 0, 0], 0) == [[0, 0, 0]]
assert three_sum([1, 2, 3, 4], 6) == [[1, 2, 3]]
```

## Common mistakes
* Not skipping repeated values: `[0, 0, 0, 0]` then reports `[0, 0, 0]` several times.
* Hard-coding the target 0 (the classic interview version).
* Running two pointers on the unsorted input.
* Using a set of tuples to deduplicate afterwards: works, but hides the O(1)-space skip logic.

## How to run
Run the demo in `main()` at the end of `three_sum.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.twopointers.threesum.three_sum
```

## Related lessons
[Pair sum](../pairsum/README.md), [remove duplicates](../removeduplicates/README.md)
(the same "skip equal neighbours" idea).
