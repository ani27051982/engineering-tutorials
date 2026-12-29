# 0/1 knapsack (`Knapsack`)

Given items with weights and values and a capacity, choose items, **each at most once**, so the
total weight fits and the total value is as large as possible.

## How it works
1. `dp[c]` = best value achievable with capacity `c` using the items considered so far; start
   with all zeros (no items).
2. For each item `(w, v)`, for `c` from `capacity` **down to** `w`:
   `dp[c] = max(dp[c], dp[c - w] + v)` (skip the item, or take it on top of the best solution for
   the remaining capacity).
3. The answer is `dp[capacity]`.

The table and the result are `long`. Values that each fit in an `int` can add up to more than
2³¹ - 1, and an `int` table would not fail: the sum wraps to a negative number, `max` then
prefers a smaller total that did not wrap, and the answer looks plausible but is wrong. Two items
worth 2·10⁹ each must give 4·10⁹, not 2·10⁹.

Iterating capacity downwards is what makes it 0/1: `dp[c - w]` still holds the value from
*before* this item, so the item cannot be counted twice.

## Complexity
| Time | Space |
|---|---|
| O(n · capacity) | O(capacity) |

This is *pseudo-polynomial*: fast when the capacity is small, but the problem is NP-hard in general.

## When to use it
- Budget allocation, cargo loading, choosing projects under a resource limit, subset-sum style
  questions.
- If items can be split, the greedy
  [fractional knapsack](../../greedy/fractionalknapsack/README.md) is optimal and much faster.

## Usage
```java
import algorithms.dynamicprogramming.knapsack.Knapsack;

Knapsack.knapsack(new int[] {1, 3, 4, 5}, new int[] {1, 4, 5, 7}, 7); // 9 (weights 3 + 4)
```
Mismatched array lengths, a negative capacity or a negative weight throw `IllegalArgumentException`.

## Common mistakes
- Looping capacity **upwards** in the 1-D version: an item can be taken many times (that is the
  unbounded knapsack).
- Greedy by value/weight ratio: not optimal for the 0/1 version.
- Adding `int` values in an `int` table: the total wraps silently (named regression test
  `knapsackTotalAbove32Bits`).
- A 2-D table of size n × capacity when only the previous row is needed.

## How to run
`Knapsack` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.dynamicprogramming.knapsack.Knapsack
# or, without make:
mvn -q compile && java -cp target/classes algorithms.dynamicprogramming.knapsack.Knapsack
```
