# Strassen's matrix multiplication (`Strassen`)

Multiplies two integer matrices using **seven** half-size products per level instead of the
eight the block formula needs, giving O(n^log₂7) ≈ O(n^2.81) instead of O(n³).

## How it works
1. Validate: both matrices non-empty and rectangular, `cols(a) == rows(b)`.
2. Pad both with zeros to `s x s`, `s` = the smallest power of two `>=` every dimension, so
   each level splits evenly into quadrants.
3. Split `A` and `B` into quadrants and compute
   ```
   M1 = (A11 + A22)(B11 + B22)    M5 = (A11 + A12) B22
   M2 = (A21 + A22) B11           M6 = (A21 - A11)(B11 + B12)
   M3 = A11 (B12 - B22)           M7 = (A12 - A22)(B21 + B22)
   M4 = A22 (B21 - B11)
   C11 = M1 + M4 - M5 + M7        C12 = M3 + M5
   C21 = M2 + M4                  C22 = M1 - M2 + M3 + M6
   ```
   each `M` being a recursive call, down to 1x1 (no cut-over, so every step is visible).
4. Cut the result back to `rows(a) x cols(b)`.

## Complexity
| Time | Space |
|---|---|
| O(n^log₂7) ≈ O(n^2.81) (T(n) = 7T(n/2) + O(n²)) | O(n²) |

Padding can almost double each dimension (a 65x65 product runs as 128x128).

## When to use it
- Large dense matrices, inside libraries, with a cut-over to the tuned naive/blocked product
  below roughly 64x64; the 18 extra additions per level make it slower for small blocks.
- Not for sparse matrices, and use it with care on floating point (it is less numerically
  stable than the naive product). Integers, as here, are exact.

## Usage
```java
import algorithms.divideandconquer.strassen.Strassen;

Strassen.strassen(new int[][] {{1, 2}, {3, 4}}, new int[][] {{5, 6}, {7, 8}}); // [[19, 22], [43, 50]]
Strassen.strassen(new int[][] {{1, 2, 3}}, new int[][] {{4}, {5}, {6}});      // [[32]]
```
An empty (`{}` or `{{}}`) or ragged matrix, or `cols(a) != rows(b)`, throws
`IllegalArgumentException`. `naiveMultiply` is the O(n³) reference.

## Common mistakes
- Forgetting to strip the padding (3x3 inputs come back as 4x4, rectangular results the wrong shape).
- A sign error in one of the combinations, e.g. `C22 = M1 - M2 + M3 + M6`.
- Padding only to `max(rows(a), cols(b))` and ignoring the inner dimension.

## How to run
`Strassen` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.divideandconquer.strassen.Strassen
# or, without make:
mvn -q compile && java -cp target/classes algorithms.divideandconquer.strassen.Strassen
```

## Related lessons
- [matrixchainmultiplication](../../dynamicprogramming/matrixchainmultiplication/README.md):
  chooses the order of many products.
- [matrix](../../../datastructures/matrix/README.md): the naive multiply, transpose and friends.
