# GCD and LCM (Euclid) (Go)

Package `tutorials/dsa/algorithms/math/gcdlcm`, file `gcd_lcm.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/math/gcdlcm/demo
```

## What it is

The greatest common divisor (largest number dividing both) and least common
multiple (smallest positive number both divide). `gcd(12, 18) = 6`,
`lcm(12, 18) = 36`. Results are always `>= 0`; `gcd(0, 0) = 0`,
`lcm(x, 0) = 0`.

## How it works

**GCD (Euclid).** Replace `(a, b)` with `(b, a mod b)` until `b = 0`; then
`a` is the answer. It works because the common divisors of `a` and `b` are
exactly those of `b` and `a mod b`. Use absolute values so the result is
never negative.

```
gcd(18, 12) -> gcd(12, 6) -> gcd(6, 0) = 6
```

**LCM.** `lcm(a, b) = |a| / gcd(a, b) * |b|`, dividing first to keep the
intermediate value small; 0 if either input is 0.

## Complexity

| | Time | Space |
|---|---|---|
| `GCD`, `LCM` | O(log min(\|a\|, \|b\|)) | O(1) |

## When to use it

Reducing fractions, synchronising periods (two events every `a` and `b`
days meet every `lcm(a, b)` days), checking coprimality before a
[modular inverse](../modularinverse/README.md).

## API

```go
func GCD(a, b int64) int64
func LCM(a, b int64) int64
```

## Usage

```go
gcdlcm.GCD(123456, 789012) // 12
gcdlcm.LCM(123456, 789012) // 8117355456
```

Range: `int64`. An LCM above 2^63 - 1 wraps silently (there is no error
return), and `math.MinInt64` has no absolute value in 64 bits; use `math/big`
for numbers that large.

## Common mistakes

* **Negative results** from `%` with negative operands (Go, C, Java, JS).
* **`a * b / gcd` overflowing**: 123456 * 789012 does not fit in 32 bits.
* **Dividing by zero** for `lcm(0, 0)`.

## Related lessons

* [Modular inverse](../modularinverse/README.md): the extended version of Euclid.
