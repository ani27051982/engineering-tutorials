# 0/1 knapsack

## What it is
Each item has a weight and a value and can be taken **at most once**. Find the
largest total value whose total weight fits in the capacity.

```python
knapsack(weights: Sequence[int], values: Sequence[int], capacity: int) -> int
```

Raises `ValueError` if the lists differ in length or a weight/capacity is negative.

## How it works
1. The full table would be `best[i][c]` = best value using the first `i` items
   with capacity `c`: either skip item `i` (`best[i-1][c]`) or take it
   (`best[i-1][c - w] + v`).
2. Row `i` only reads row `i - 1`, so keep **one row** `best[c]`.
3. For each item `(w, v)`, loop capacities **from high to low**:
   `best[c] = max(best[c], best[c - w] + v)`. Going downward means `best[c - w]`
   still holds the previous item's row, so the item is used at most once.
4. The answer is `best[capacity]`.

## Complexity
O(n · capacity) time, O(capacity) space. This is *pseudo-polynomial*: it grows
with the numeric value of `capacity`, not with its number of digits.

## When to use it
* Choosing items under a budget (weight, cost, time) where items cannot be split.
* Divisible items: fractional knapsack with a greedy rule. Unlimited copies:
  the unbounded knapsack (same loop, capacities upward).

## Usage
```python
from algorithms.dynamicprogramming.knapsack import knapsack

assert knapsack([10, 20, 30], [60, 100, 120], 50) == 220   # items 2 and 3
assert knapsack([1], [5], 10) == 5                         # each item once
```

## Common mistakes
* Looping capacities **upward** in the one-row version: an item can be taken twice.
* Greedy by value/weight ratio: optimal only for the fractional version.
* A 32-bit table in other languages (or a NumPy `int32` row): two items worth 2·10^9 each add up to
  4·10^9, which wraps, and `max` then quietly keeps a smaller total. Python integers do not overflow.
* Huge capacities (say 10^9): the table does not fit; use a different formulation.

## How to run
Run the demo in `main()` at the end of `knapsack.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.dynamicprogramming.knapsack.knapsack
```
