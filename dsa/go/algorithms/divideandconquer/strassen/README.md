# Strassen matrix multiplication (Go)

Package `tutorials/dsa/algorithms/divideandconquer/strassen`, file `strassen.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/divideandconquer/strassen/demo
```

## What it is

Multiplying two n x n matrices the schoolbook way needs n^3 scalar
multiplications. Strassen (1969) splits each matrix into four blocks and
gets the product from **seven** block products instead of eight, which
gives O(n^log2(7)) ≈ O(n^2.81).

## How it works

1. Validate: non-empty, rectangular, `cols(a) == rows(b)`.
2. Pad both to `s x s` with zeros, `s` = the smallest power of two
   `>= max(rows(a), cols(a), cols(b))`.
3. Split into quadrants and compute
   `M1 = (A11+A22)(B11+B22)`, `M2 = (A21+A22)B11`, `M3 = A11(B12-B22)`,
   `M4 = A22(B21-B11)`, `M5 = (A11+A12)B22`, `M6 = (A21-A11)(B11+B12)`,
   `M7 = (A12-A22)(B21+B22)`, each recursively.
4. Combine: `C11 = M1+M4-M5+M7`, `C12 = M3+M5`, `C21 = M2+M4`,
   `C22 = M1-M2+M3+M6`.
5. Cut the result back to `rows(a) x cols(b)`.

This lesson recurses down to 1x1 blocks; production code switches to the
naive product below a cut-off (often 32-128), because the 18 block
additions dominate for small blocks.

## Complexity

| | Time | Space |
|---|---|---|
| naive | O(n^3) | O(1) extra |
| `Strassen` | O(n^2.81) | O(n^2) |

## When to use it

Large dense matrices where the constant factor pays off. For integer or
exact arithmetic it is safe; with floats it is slightly less numerically
stable than the naive product. Small or sparse matrices: use the naive or a
sparse method.

## API

```go
func Strassen(a, b [][]int) ([][]int, error)
// ErrEmptyMatrix, ErrRaggedMatrix, ErrDimensionMismatch
```

## Usage

```go
c, _ := strassen.Strassen([][]int{{1, 2}, {3, 4}}, [][]int{{5, 6}, {7, 8}})
// [[19 22] [43 50]]
```

## Common mistakes

* **Not stripping the padding**: a 3x3 product comes back 4x4.
* **Sign errors**, especially `C22 = M1 - M2 + M3 + M6`.
* **Padding only to max(rows(a), cols(b))**: the inner dimension must fit too.

## Related lessons

* [Matrix chain multiplication](../../dynamicprogramming/matrixchainmultiplication/README.md):
  which order to multiply many matrices in.
* [Closest pair](../closestpair/README.md)
