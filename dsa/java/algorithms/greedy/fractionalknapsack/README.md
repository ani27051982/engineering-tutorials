# Fractional knapsack (`FractionalKnapsack`)

Fill a knapsack of capacity `C` with items of weight `w_i` and value `v_i` for maximum value,
where any **fraction** of an item may be taken (gold dust, not gold bars).

## How it works
1. Sort items by value per unit of weight `v_i / w_i`, highest first. Compare two items by
   cross-multiplying, `v_i · w_j` vs `v_j · w_i`, so no floating-point rounding can reorder them.
   Ties keep the lower index first (the total is the same either way).
2. For each item take `min(w_i, room)` units, adding `v_i · take / w_i`, until the knapsack is full.
3. Only the last item taken can be partial.

**Why greedy works here:** if an optimal load contained some weight of a lower-ratio item while
a higher-ratio item was not fully taken, swapping equal weights would raise the value. With
whole items (0/1 knapsack) that swap is impossible, which is why 0/1 needs DP.

## Complexity
| Time | Space |
|---|---|
| O(n log n) | O(n) |

## When to use it
- Resources that can be split: bandwidth, budget, liquids, time shares.
- Not for indivisible items: use [knapsack](../../dynamicprogramming/knapsack/README.md).

## Usage
```java
import algorithms.greedy.fractionalknapsack.FractionalKnapsack;

FractionalKnapsack.fractionalKnapsack(new int[] {10, 20, 30}, new int[] {60, 100, 120}, 50); // 240.0
FractionalKnapsack.fractionalKnapsack(new int[] {3}, new int[] {10}, 1);                     // 3.333...
```
Different lengths, a negative capacity, a weight `<= 0` or a value `< 0` throws
`IllegalArgumentException`. No items or capacity 0 gives `0.0`. Compare results with a tolerance.

## Common mistakes
- Integer division when taking a fraction (`10 * 1 / 3` gives 3, not 3.33).
- Sorting by value or by weight instead of by ratio.
- Comparing ratios as doubles; usually fine, but cross-multiplication is exact.

## How to run
`FractionalKnapsack` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.greedy.fractionalknapsack.FractionalKnapsack
# or, without make:
mvn -q compile && java -cp target/classes algorithms.greedy.fractionalknapsack.FractionalKnapsack
```

## Related lessons
- [knapsack](../../dynamicprogramming/knapsack/README.md): the 0/1 version, where greedy fails.
