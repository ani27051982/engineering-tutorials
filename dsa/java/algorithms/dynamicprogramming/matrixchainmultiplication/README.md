# Matrix chain multiplication (`MatrixChainMultiplication`)

Given matrices `A1 … An` where `Ai` is `dims[i-1] x dims[i]`, find the order of
multiplications with the fewest scalar multiplications. The product is the same for every
order (associativity); the cost is not: for `10x30`, `30x5`, `5x60`,
`(A1A2)A3` costs 4,500 and `A1(A2A3)` costs 27,000.

## How it works
1. Multiplying a `p x q` by a `q x r` matrix costs `p · q · r`.
2. `cost[i][j]` = cheapest way to multiply `Ai..Aj`; a single matrix costs 0.
3. The last multiplication of `Ai..Aj` splits it at some `k` (`i <= k < j`):
   `cost[i][j] = min over k of cost[i][k] + cost[k+1][j] + dims[i-1] · dims[k] · dims[j]`.
   `dims[k]` is the inner dimension the two halves share.
4. Fill by increasing chain length, so both halves are always ready, and record the best `k`.
5. **Tie-break:** scan `k` upwards and replace only on a strictly smaller cost, so the smallest
   optimal split wins.
6. Rebuild the answer from the recorded splits: `"Ai"` for one matrix, otherwise
   `"(" + left + right + ")"`.

## Complexity
| Time | Space |
|---|---|
| O(n³) | O(n²) |

## When to use it
- Ordering a chain of matrix products, and as the model for every **interval DP** (optimal
  binary search tree, polygon triangulation, burst balloons, merging stones): "best way to
  combine a range = best split point + the two sub-ranges".
- Not needed when all matrices are square: every order costs the same.

## Usage
```java
import algorithms.dynamicprogramming.matrixchainmultiplication.MatrixChainMultiplication;

var r = MatrixChainMultiplication.matrixChain(new int[] {40, 20, 30, 10, 30});
r.cost();             // 26000
r.parenthesization(); // "((A1(A2A3))A4)"
MatrixChainMultiplication.matrixChain(new int[] {10, 10, 10, 10}).parenthesization(); // "(A1(A2A3))"
```
Fewer than two dimensions (no matrix) or a dimension `<= 0` throws `IllegalArgumentException`.
If even the cheapest order costs more than a `long` can hold, the answer is an
`ArithmeticException`, not a wrapped number.

## Common mistakes
- Off by one between dimension indices and matrix indices: the split cost uses
  `dims[i-1]`, `dims[k]` and `dims[j]`.
- Taking the last minimising `k` (`<=` instead of `<`), which changes the parenthesisation on ties.
- Filling the table row by row instead of by chain length, reading cells not computed yet.
- `int` overflow in the cost of long chains; the code uses `long`.
- Overflow in a split you do **not** want. For `[1, 2²², 2²², 2²²]` the best order costs 2⁴⁵, but
  the other split needs 2⁶⁶ multiplications for `A2A3` alone. Wrapped to 64 bits that is 0, so the
  worst order looks like the best. The code saturates at `Long.MAX_VALUE`, so a cost too large to count
  always loses (named regression test `matrixChainOverflowingSplitIsNotChosen`).

## How to run
`MatrixChainMultiplication` has a `main` that demonstrates this lesson and prints each step. From
the repository root:
```bash
cd dsa/java
make run CLASS=algorithms.dynamicprogramming.matrixchainmultiplication.MatrixChainMultiplication
# or, without make:
mvn -q compile && java -cp target/classes algorithms.dynamicprogramming.matrixchainmultiplication.MatrixChainMultiplication
```

## Related lessons
- [divideandconquer/strassen](../../divideandconquer/strassen/README.md): makes each single
  product cheaper; this lesson chooses which products to do.
- [knapsack](../knapsack/README.md): another table DP, over items and capacity instead of ranges.
