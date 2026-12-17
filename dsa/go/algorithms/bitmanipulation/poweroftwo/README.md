# Power of two check (Go)

Package `tutorials/dsa/algorithms/bitmanipulation/poweroftwo`, file `power_of_two.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/bitmanipulation/poweroftwo/demo
```

## What it is

Is `n` one of 1, 2, 4, 8, ...? In binary a power of two has exactly one 1
bit, and that can be tested in O(1).

## How it works

1. `n > 0` (checked first: rules out 0 and every negative number).
2. `n & (n - 1) == 0`: clearing the lowest set bit leaves nothing, so there
   was only one.

```
n = 0100 0000    n - 1 = 0011 1111    n & (n-1) = 0
n = 0110 0000    n - 1 = 0101 1111    n & (n-1) = 0100 0000
```

## Complexity

O(1) time and space.

## When to use it

Checking sizes for power-of-two buffers, hash tables and FFT; rounding up to
the next power of two; validating alignment.

## API

```go
func IsPowerOfTwo(n int64) bool
```

## Usage

```go
poweroftwo.IsPowerOfTwo(64) // true
poweroftwo.IsPowerOfTwo(0)  // false
```

## Common mistakes

* **`n & (n-1) == 0` alone** says 0 is a power of two.
* **Operator precedence** in C, Java and JavaScript: `n & (n - 1) == 0`
  parses as `n & ((n - 1) == 0)`. Go binds `&` tighter than `==`, but
  parenthesise anyway.
* **Letting a negative number reach the bit test**: `-2^31` has one bit set.

## Related lessons

* [Count set bits](../countsetbits/README.md): power of two means popcount == 1.
