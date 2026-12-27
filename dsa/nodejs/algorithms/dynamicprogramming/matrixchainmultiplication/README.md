# Matrix chain multiplication

Matrix multiplication is associative, so `A1 A2 A3` can be computed as `(A1A2)A3` or
`A1(A2A3)`, but the number of scalar multiplications can differ enormously. Find the
cheapest order.

File: [`matrix-chain-multiplication.js`](matrix-chain-multiplication.js) ·
API: `matrixChain(dims)` → `{ cost, parenthesization }`

`Ai` has shape `dims[i-1] x dims[i]`; multiplying a `p x q` by a `q x r` matrix costs `p * q * r`.

## How it works (interval DP)
1. `cost[i][j]` = cheapest way to multiply `Ai..Aj`; `cost[i][i] = 0`.
2. The last multiplication splits the chain after some `Ak` (`i <= k < j`):
   `cost[i][j] = min over k of cost[i][k] + cost[k+1][j] + dims[i-1] * dims[k] * dims[j]`.
3. Fill by increasing chain length so both halves are already known; remember the best `k`.
4. Rebuild the parenthesization from the `split` table: `paren(i, i) = "Ai"`,
   `paren(i, j) = "(" + paren(i, k) + paren(k+1, j) + ")"`.
5. Ties: keep the **smallest** `k` (replace only on a strictly smaller cost), so the output is
   unique: `[10, 10, 10, 10]` gives `"(A1(A2A3))"`.

Example: `dims = [10, 30, 5, 60]` → `(A1A2)A3` costs 10·30·5 + 10·5·60 = 4500, while
`A1(A2A3)` costs 30·5·60 + 10·30·60 = 27000.

## Complexity
Time O(n^3), space O(n^2) for `n` matrices.

## When to use it
- Ordering a product of matrices (graphics transforms, ML layers) before computing it.
- The template for every "best way to split an interval" DP: optimal BST, polygon
  triangulation, burst balloons, boolean parenthesization.

## Usage
```js
import { matrixChain } from './matrix-chain-multiplication.js';

matrixChain([10, 30, 5, 60]);   // { cost: 4500, parenthesization: '((A1A2)A3)' }
matrixChain([10, 20]);          // { cost: 0, parenthesization: 'A1' }
matrixChain([10, 0, 5]);        // throws RangeError
```

## Common mistakes
- Off-by-one between matrix and dimension indices: the shared dimension of split `k` is `dims[k]`.
- Iterating `i` and `j` directly instead of by chain length, reading cells not yet computed.
- Taking the last minimising `k` (`<=`) instead of the first: same cost, different string.
- Trusting a cost above 2^53 - 1: it is rounded, and two orders with different costs can look equal.
  The lesson throws `RangeError` when the minimum itself is that large. A *split* that large is
  harmless here, because it stays large and loses; in 64-bit integers it can wrap to 0 and win
  (`[1, 2^22, 2^22, 2^22]`: `A2A3` alone costs 2^66).
- Forgetting that `n` matrices need `n + 1` dimensions.

## How to run
`matrix-chain-multiplication.js` ends with a small `main()` demo that prints each step. It
runs only when the file is executed directly; importing it (as the tests and `index.js` do)
prints nothing.

```bash
cd dsa/nodejs
node algorithms/dynamicprogramming/matrixchainmultiplication/matrix-chain-multiplication.js
```

## Related lessons
[strassen](../../divideandconquer/strassen/README.md) (multiplying the matrices themselves),
[knapsack](../knapsack/README.md), [editdistance](../editdistance/README.md).
