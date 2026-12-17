# Count set bits (Go)

Package `tutorials/dsa/algorithms/bitmanipulation/countsetbits`, file `count_set_bits.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/bitmanipulation/countsetbits/demo
```

## What it is

The number of 1 bits in an integer (popcount, Hamming weight). `11 = 1011b`
has 3. Inputs are `0 <= n < 2^31`.

## How it works

1. Reject `n < 0` or `n >= 2^31`.
2. While `n != 0`: `n &= n - 1` and count one.

`n - 1` flips the lowest set bit and every bit below it, so `n & (n - 1)` is
`n` with its lowest set bit cleared:

```
n       = 1011 1000
n - 1   = 1011 0111
n&(n-1) = 1011 0000
```

## Complexity

| | Time | Space |
|---|---|---|
| shift and test every bit | O(number of bits) | O(1) |
| `CountSetBits` (Kernighan) | O(number of set bits) | O(1) |

## When to use it

Hamming distance (`popcount(a ^ b)`), sizes of bit-mask subsets, bitboards.
In production Go use `math/bits.OnesCount`, which compiles to one CPU
instruction where available.

## API

```go
func CountSetBits(n int64) (int, error) // ErrOutOfRange
```

## Usage

```go
countsetbits.CountSetBits(255) // 8
```

## Common mistakes

* **Infinite loop on negative input** with an arithmetic right shift
  (`n >>= 1` keeps the sign bit set forever).
* **Counting every bit position** when the trick only needs one step per 1.

## Related lessons

* [Power of two](../poweroftwo/README.md): the same `n & (n - 1)` trick.
* [Subsets as bit masks](../bitmasksubsets/README.md)
