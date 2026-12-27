# Matrix chain multiplication (Go)

Package `tutorials/dsa/algorithms/dynamicprogramming/matrixchainmultiplication`, file `matrix_chain.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/dynamicprogramming/matrixchainmultiplication/demo
```

## What it is

Matrix multiplication is associative, so `A1 A2 A3` can be computed as
`(A1A2)A3` or `A1(A2A3)`, but the number of scalar multiplications can
differ enormously. Given `dims` (matrix `Ai` is `dims[i-1] x dims[i]`), find
the cheapest order and its cost.

## How it works

1. `cost[i][j]` = cheapest way to compute `Ai..Aj`; `cost[i][i] = 0`.
2. For every split `k` in `i..j-1`:
   `cost[i][k] + cost[k+1][j] + dims[i-1] * dims[k] * dims[j]`; the last
   term is the final product of the two halves.
3. Fill by increasing chain length so both halves are known; remember the
   best `k` in `split[i][j]`.
4. **Tie-break**: scan `k` upwards and replace only on a *strictly* smaller
   cost, so the smallest optimal `k` wins and the answer is unique.
5. Rebuild the string recursively: `"Ai"` for one matrix, otherwise
   `"(" + left + right + ")"`.

## Complexity

| | Time | Space |
|---|---|---|
| `MatrixChain` | O(n^3) | O(n^2) |

## When to use it

Ordering a chain of matrix products, and as the model for every "interval
DP" (optimal binary search tree, polygon triangulation, burst balloons).
Not needed when all matrices are square (every order costs the same).

## API

```go
type Result struct {
	Cost             int    `json:"cost"`
	Parenthesization string `json:"parenthesization"`
}
func MatrixChain(dims []int) (Result, error)
// ErrNoMatrix, ErrNonPositiveDimension, ErrCostOverflow
```

## Usage

```go
r, _ := matrixchainmultiplication.MatrixChain([]int{10, 20, 30})
// r.Cost == 6000, r.Parenthesization == "(A1A2)"
```

## Common mistakes

* **Mixing up the dims index and the matrix index**: the shared dimension
  of split `k` is `dims[k]`, the outer ones `dims[i-1]` and `dims[j]`.
* **Keeping the last minimising `k`** (`<=`): the cost is the same but the
  string differs (`[10, 10, 10, 10]` must give `"(A1(A2A3))"`).
* **Overflow in a split you do not want**: for `[1, 2^22, 2^22, 2^22]` the best
  order costs 2^45, but the other split needs 2^66 multiplications for `A2A3`
  alone. Wrapped to 64 bits that is 0, so the worst order looks like the best.
  The code saturates instead, and returns `ErrCostOverflow` when no order has a
  cost that fits.
* **Filling by `i` instead of by length**: a half may not be computed yet.

## Related lessons

* [Strassen](../../divideandconquer/strassen/README.md): how to multiply one
  pair of matrices faster.
* [Knapsack](../knapsack/README.md), [LCS](../longestcommonsubsequence/README.md):
  other table-filling DPs.
