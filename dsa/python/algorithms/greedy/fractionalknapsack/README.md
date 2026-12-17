# Fractional knapsack

## What it is
A knapsack holds at most `capacity` units of weight. Each item has a weight and a value,
and **any fraction** of an item may be taken (think gold dust, not gold bars). Find the
largest total value.

```python
fractional_knapsack(weights: Sequence[int], values: Sequence[int], capacity: int) -> float
```

Raises `ValueError` if the lists differ in length, `capacity < 0`, a weight is `<= 0` or a
value is `< 0`. Empty input or capacity 0 gives `0.0`.

## How it works
1. Sort the items by value per unit of weight, `values[i] / weights[i]`, highest first.
   Compare `v_i * w_j` with `v_j * w_i` (cross-multiplication) so the order is exact.
2. Walk the items; take `min(weight, room)` of each, adding `value * take / weight`.
3. Stop when the room is 0.

**Why greedy works here.** Suppose an optimal load holds some weight of a worse-ratio item
while a better-ratio item is not fully used. Swapping that weight for the better item
never lowers the value. Splitting is what makes this possible; for whole items
(0/1 knapsack) greedy fails and you need DP.

Example: weights `[10, 20, 30]`, values `[60, 100, 120]`, capacity 50. Ratios 6, 5, 4:
take all of item 0 (60), all of item 1 (100), and 20/30 of item 2 (80): **240**.

## Complexity
O(n log n) time (the sort), O(n) space for the order.

## When to use it
* Resources that are divisible: bandwidth, budget, liquids, time slices.
* As the upper bound in branch-and-bound for the 0/1 knapsack.
* Not for indivisible items: use [0/1 knapsack](../../dynamicprogramming/knapsack/README.md).

## Usage
```python
from algorithms.greedy.fractionalknapsack import fractional_knapsack

assert fractional_knapsack([10, 20, 30], [60, 100, 120], 50) == 240.0
assert abs(fractional_knapsack([3], [10], 1) - 10 / 3) < 1e-9
```

## Common mistakes
* Integer division of the fraction (`value * take // weight`): 1/3 of value 10 becomes 3.
* Sorting by value or by weight instead of by ratio.
* Comparing float ratios: `0.1 + 0.2`-style rounding can reorder equal ratios (harmless
  for the total, but cross-multiplication keeps the order exact and reproducible).
* Comparing the float result with `==` in tests; use a tolerance.

## How to run
Run the demo in `main()` at the end of `fractional_knapsack.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.greedy.fractionalknapsack.fractional_knapsack
```

## Related lessons
[0/1 knapsack](../../dynamicprogramming/knapsack/README.md) (why greedy fails without splitting),
[activity selection](../activityselection/README.md).
