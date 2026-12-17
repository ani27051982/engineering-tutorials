# Container with most water

## What it is
Vertical walls stand at positions `0..n-1` with the given heights. Pick two walls
`i < j`; they hold `(j - i) * min(h[i], h[j])` units of water. Find the maximum.

```python
max_area(heights: Sequence[int]) -> int
```

## How it works
1. Start with the widest pair: `i = 0`, `j = n - 1`.
2. Record the area of the current pair.
3. Move the pointer at the **shorter** wall inward (on a tie, move `j`).
   Moving the taller wall can only shrink the width while the shorter wall still
   limits the height, so that pair can never beat the current one.
4. Stop when the pointers meet; return the best area seen.

## Complexity
O(n) time, O(1) space (versus O(n²) for all pairs).

## When to use it
* Any "best pair under a min/width trade-off" problem where you can prove that
  one side is never useful again.
* Not for "trapping rain water", which sums water over every position (a different two-pointer rule).

## Usage
```python
from algorithms.twopointers.containerwithmostwater import max_area

assert max_area([1, 8, 6, 2, 5, 4, 8, 3, 7]) == 49   # walls at 1 and 8: 7 * 7
assert max_area([2]) == 0
```

## Common mistakes
* Moving the taller wall: can skip the best container.
* Using `max` instead of `min` of the two heights.
* Forgetting that fewer than two walls hold nothing (`0`).

## How to run
Run the demo in `main()` at the end of `container_with_most_water.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.twopointers.containerwithmostwater.container_with_most_water
```
