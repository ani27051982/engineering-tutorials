# Matrix chain multiplication

## What it is
Matrix multiplication is associative, so `A1 A2 A3` can be computed as `(A1A2)A3` or
`A1(A2A3)`, with very different costs. Given the shapes, find the bracketing with the
fewest scalar multiplications. Matrix `Ai` (1-based) has shape `dims[i-1] x dims[i]`.

```python
matrix_chain(dims: Sequence[int]) -> MatrixChainResult  # {"cost": int, "parenthesization": str}
```

Raises `ValueError` if there is no matrix (`len(dims) < 2`) or a dimension is `<= 0`.

For `dims = [10, 20, 30]`: one product, cost `10 · 20 · 30 = 6000`, written `"(A1A2)"`.

## How it works (interval DP)
1. `cost[i][j]` = cheapest way to compute `Ai..Aj`; `cost[i][i] = 0`.
2. The last multiplication splits the chain after some `k`:
   `cost[i][j] = min over i <= k < j of cost[i][k] + cost[k+1][j] + dims[i-1]·dims[k]·dims[j]`.
   `dims[k]` is the dimension shared by `Ak` and `A(k+1)`.
3. Fill by increasing chain length (2, 3, ..., n) so both halves are already known.
4. Remember the best `k` in `split[i][j]`; rebuild the bracketing from `split[1][n]`.

**Tie-break.** Several splits can be optimal. Scanning `k` upwards and replacing only on
a strictly smaller cost keeps the **smallest** `k`, so `[10, 10, 10, 10]` gives
`"(A1(A2A3))"`. Every product of two or more matrices gets exactly one pair of
parentheses; a single matrix is just `"A1"`.

CLRS example `[30, 35, 15, 5, 10, 20, 25]`: cost 15125, `"((A1(A2A3))((A4A5)A6))"`.

## Complexity
O(n³) time (n² sub-chains × n splits), O(n²) space for `cost` and `split`.

## When to use it
* The textbook example of **interval DP**: the same pattern solves optimal BST,
  polygon triangulation, burst balloons and boolean parenthesisation.
* Query planners order joins with the same idea (plus heuristics, since real costs vary).
* Not needed for one or two matrices; NumPy's `multi_dot` does this for you.

## Usage
```python
from algorithms.dynamicprogramming.matrixchainmultiplication import matrix_chain

result = matrix_chain([40, 20, 30, 10, 30])
assert result == {"cost": 26000, "parenthesization": "((A1(A2A3))A4)"}
assert matrix_chain([10, 20])["parenthesization"] == "A1"
```

## Common mistakes
* Off-by-one between the dims index and the matrix index: the shared dimension of
  split `k` is `dims[k]`, the outer ones are `dims[i-1]` and `dims[j]`.
* Filling the table by `i` instead of by chain length, reading halves not computed yet.
* In fixed-width languages, overflow in a split you do *not* want: for `[1, 2^22, 2^22, 2^22]` the
  best order costs 2^45, but `A2A3` alone needs 2^66 multiplications, which wraps to 0 in 64 bits, so
  the worst order looks like the best. Python integers do not overflow.
* `<=` when comparing costs: keeps the *last* optimal `k` and changes the bracketing.

## How to run
Run the demo in `main()` at the end of `matrix_chain_multiplication.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.dynamicprogramming.matrixchainmultiplication.matrix_chain_multiplication
```

## Related lessons
[Strassen](../../divideandconquer/strassen/README.md) (the multiplication itself),
[longest common subsequence](../longestcommonsubsequence/README.md) (another 2-D table).
