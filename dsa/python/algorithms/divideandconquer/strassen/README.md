# Strassen's matrix multiplication

## What it is
Multiplying two `n × n` matrices naively costs n³ scalar multiplications. Splitting
each matrix into four `n/2` blocks, the naive block product needs **8** half-size
products; Strassen (1969) found identities that need only **7**, which lowers the
exponent from 3 to log₂7 ≈ 2.81.

```python
strassen(a: Sequence[Sequence[int]], b: Sequence[Sequence[int]]) -> list[list[int]]
```

Returns the exact integer product `a × b` (`rows(a) × cols(b)`). Raises `ValueError` for an
empty (`[]` or `[[]]`) or ragged matrix, or when `cols(a) != rows(b)`.

## How it works
1. Pad both matrices with zeros to `s × s`, `s` = smallest power of two
   `>= max(rows(a), cols(a), cols(b))`, so every split is even.
2. Split into blocks `A11, A12, A21, A22` and `B11, ...`.
3. Compute seven products recursively:
   ```
   M1 = (A11 + A22)(B11 + B22)     M5 = (A11 + A12) B22
   M2 = (A21 + A22) B11            M6 = (A21 - A11)(B11 + B12)
   M3 = A11 (B12 - B22)            M7 = (A12 - A22)(B21 + B22)
   M4 = A22 (B21 - B11)
   ```
4. Combine:
   ```
   C11 = M1 + M4 - M5 + M7         C12 = M3 + M5
   C21 = M2 + M4                   C22 = M1 - M2 + M3 + M6
   ```
5. A 1×1 product is a single multiplication. Cut the result back to `rows(a) × cols(b)`.

This version recurses all the way to 1×1 so the algorithm is visible unchanged. Real
implementations switch to the naive product below about 64×64, where the extra
additions cost more than the saved multiplication.

## Complexity
| Method | Time |
|---|---|
| naive | O(n³) |
| Strassen | O(n^log₂7) ≈ O(n^2.81) (T(n) = 7T(n/2) + O(n²)) |

O(n²) extra space per recursion level for the sums, O(log n) depth.

## When to use it
* Large dense matrices of exact numbers (integers, finite fields), above a cut-over size.
* Rarely in floating point: it is less numerically stable, and tuned BLAS libraries
  (blocked, vectorised O(n³)) win for most practical sizes.
* Mostly a lesson in how saving one recursive call changes the exponent (master theorem).

## Usage
```python
from algorithms.divideandconquer.strassen import strassen

assert strassen([[1, 2], [3, 4]], [[5, 6], [7, 8]]) == [[19, 22], [43, 50]]
assert strassen([[1, 2, 3], [4, 5, 6]], [[7, 8], [9, 10], [11, 12]]) == [[58, 64], [139, 154]]
```

## Common mistakes
* Not stripping the padding: a 3×3 product comes back 4×4.
* Sign errors in the combination, most often `C22 = M1 - M2 + M3 + M6`.
* Padding to `max(rows, cols)` of one matrix only, so rectangular inputs do not fit.

## How to run
Run the demo in `main()` at the end of `strassen.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.divideandconquer.strassen.strassen
```

## Related lessons
[Matrix chain multiplication](../../dynamicprogramming/matrixchainmultiplication/README.md)
(which order to multiply in), [closest pair](../closestpair/README.md).
