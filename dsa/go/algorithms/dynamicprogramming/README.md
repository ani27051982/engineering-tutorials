# Dynamic programming (Go)

Package `tutorials/dsa/algorithms/dynamicprogramming`, file
`dynamic_programming.go`.

## What it is

Dynamic programming (DP) solves a problem by combining answers to smaller
versions of the same problem, computing each smaller answer only once. It
applies when a problem has:

* **overlapping subproblems**: the same smaller question is asked many
  times (naive Fibonacci asks for F(2) an exponential number of times);
* **optimal substructure**: the best answer is built from best answers to
  the smaller questions.

Two styles, both shown with Fibonacci:

* **Top-down / memoisation** (`FibonacciMemo`): write the natural recursion
  and cache each result.
* **Bottom-up / tabulation** (`FibonacciBottomUp`): fill the table from the
  base cases upwards. No recursion, and often the table can shrink (here to
  two variables).

Problems in this lesson:

| Function | Question | State |
|---|---|---|
| `FibonacciMemo`, `FibonacciBottomUp` | F(n), with F(0)=0, F(1)=1 | F(k) |
| `CoinChange` | fewest coins summing to an amount, unlimited copies | `dp[x]` = fewest coins for x |
| `LCS` | length of the longest common subsequence | `dp[i][j]` for prefixes |
| `Knapsack` | 0/1 knapsack: best value within a weight limit | `dp[c]` = best value at capacity c |

## When to use it

When brute force re-solves the same subproblems: counting paths, optimising
cost, string similarity (diff tools, spell checkers, DNA alignment), resource
allocation.

## Complexity

| Function | Time | Space |
|---|---|---|
| `FibonacciMemo` | O(n) | O(n) |
| `FibonacciBottomUp` | O(n) | O(1) |
| `CoinChange` | O(amount * coins) | O(amount) |
| `LCS` | O(len(a) * len(b)) | O(len(a) * len(b)) |
| `Knapsack` | O(items * capacity) | O(capacity) |

## API

```go
const MaxFibonacci = 92 // F(93) overflows int64

func FibonacciMemo(n int) (int64, error)     // ErrNegativeInput, ErrOverflow
func FibonacciBottomUp(n int) (int64, error)
func CoinChange(coins []int, amount int) int // -1 if impossible
func LCS(a, b string) int                    // compares runes
func Knapsack(weights, values []int, capacity int) (int, error) // ErrLengthMismatch, ErrNegativeInput
```

## Usage

```go
f, _ := dp.FibonacciBottomUp(70)                   // 190392490709135
dp.CoinChange([]int{1, 3, 4}, 6)                   // 2 (3+3); greedy would give 3
dp.LCS("AGGTAB", "GXTXAYB")                        // 4 ("GTAB")
best, _ := dp.Knapsack([]int{1, 3, 4, 5}, []int{1, 4, 5, 7}, 7) // 9
```

## Common mistakes

* **Greedy coin change.** Taking the largest coin first fails for
  `{1, 3, 4}` and amount 6 (4+1+1 instead of 3+3).
* **Knapsack inner loop running upwards** with a 1-D table: an item can then
  be used several times, which solves the *unbounded* knapsack instead.
* **Overflow.** F(93) does not fit in int64; this package returns
  `ErrOverflow` instead of a wrapped-around number. Languages that use
  doubles are exact only up to 2^53 (F(78)).
* **Comparing bytes in LCS** when the input may hold multi-byte UTF-8
  characters; this version converts to runes first.
* **Memoising with a map that is shared between calls** without thinking
  about concurrency. Here each call gets its own map.
