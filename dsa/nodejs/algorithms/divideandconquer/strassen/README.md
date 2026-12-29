# Strassen matrix multiplication

Multiplying two `n x n` matrices the schoolbook way takes n^3 scalar multiplications. Splitting
each matrix into four quadrants gives 8 half-size products, which is still O(n^3). Strassen
(1969) found a way with **7** half-size products, giving O(n^log2 7) ≈ O(n^2.81).

File: [`strassen.js`](strassen.js) · API: `strassen(a, b)` → `a x b`

## How it works
1. Check shapes (non-empty, rectangular, `cols(a) === rows(b)`).
2. Pad both matrices with zeros to `s x s`, `s` the smallest power of two covering every dimension.
3. Split into quadrants `A11 A12 A21 A22` and `B11 B12 B21 B22`, and compute recursively:

   | | |
   |---|---|
   | M1 = (A11 + A22)(B11 + B22) | M5 = (A11 + A12) B22 |
   | M2 = (A21 + A22) B11 | M6 = (A21 - A11)(B11 + B12) |
   | M3 = A11 (B12 - B22) | M7 = (A12 - A22)(B21 + B22) |
   | M4 = A22 (B21 - B11) | |

4. Combine: `C11 = M1 + M4 - M5 + M7`, `C12 = M3 + M5`, `C21 = M2 + M4`,
   `C22 = M1 - M2 + M3 + M6`.
5. The base case is a 1x1 product. Cut the padded result back to rows(a) x cols(b).

## Complexity
| method | time | space |
|---|---|---|
| naive triple loop | O(n^3) | O(1) extra |
| Strassen (this lesson, recursing to 1x1) | O(n^2.81) | O(n^2) |

The recurrence is T(n) = 7 T(n/2) + O(n^2). In practice the extra additions and allocations
make Strassen slower than the naive loop for small matrices, so libraries switch to the naive
product below a threshold (often 32-128). This lesson recurses to 1x1 to keep the idea visible.

## When to use it
- Very large dense matrices where the asymptotic saving beats the overhead.
- As the classic example of a recurrence where saving one sub-problem changes the exponent.
- Not for floating-point work that needs the best numerical stability, and not for sparse matrices.

## Usage
```js
import { strassen } from './strassen.js';

strassen([[1, 2], [3, 4]], [[5, 6], [7, 8]]);   // [[19, 22], [43, 50]]
strassen([[1, 2, 3]], [[1], [2], [3]]);         // [[14]] (padded to 4x4, then cut back)
strassen([[1, 2]], [[1, 2]]);                   // throws RangeError (1x2 times 1x2)
```

## Common mistakes
- Not stripping the zero padding: a 3x3 result comes back as 4x4.
- A sign error in `C22 = M1 - M2 + M3 + M6` (or swapping the operands of M6/M7).
- Padding only to the size of `a` when `b` has more columns.
- Expecting the exact range of the naive product. `M1` multiplies two *sums* and the large terms
  cancel later, so an intermediate value can pass 2^53 and be rounded while the true answer is
  small. With entries around 6.7·10^7 a 2x2 product came out wrong by 1. The lesson checks every
  sum and product and throws `RangeError` instead. (64-bit integers that wrap do not have this
  problem: the wrap cancels too.)
- Returning `-0`: in JavaScript `0 * -1` is `-0`, which `console.log` prints as `-0` and
  `assert.deepStrictEqual` treats as different from `0`. The base case adds `0` to turn it into `0`.

## How to run
`strassen.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/divideandconquer/strassen/strassen.js
```

## Related lessons
[matrixchainmultiplication](../../dynamicprogramming/matrixchainmultiplication/README.md),
[matrix](../../../datastructures/matrix/README.md) (naive multiply), [closestpair](../closestpair/README.md).
