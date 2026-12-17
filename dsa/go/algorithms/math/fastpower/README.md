# Fast exponentiation (square and multiply) (Go)

Package `tutorials/dsa/algorithms/math/fastpower`, file `fast_power.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/math/fastpower/demo
```

## What it is

`base^exp mod m` in O(log exp) multiplications instead of `exp`. The
result is always in `[0, m)`.

## How it works

Write the exponent in binary; `base^13 = base^8 * base^4 * base^1` because
`13 = 1101b`.

1. Normalise the base into `[0, m)`: `((base % m) + m) % m`.
2. `result = 1 % m` (so `m = 1` gives 0), `b = base`.
3. While `exp > 0`: if the lowest bit of `exp` is 1, `result = result * b % m`;
   then `b = b * b % m` and `exp >>= 1`.

Reducing after every product keeps all values below `m^2`. The modulus is
limited to `MaxModulus = 94,906,265` so that `(m - 1)^2 < 2^53`, which keeps
the float-based languages of this tutorial exact.

## Complexity

| | Time | Space |
|---|---|---|
| repeated multiplication | O(exp) | O(1) |
| `FastPower` | O(log exp) | O(1) |

## When to use it

Modular arithmetic everywhere: RSA and Diffie-Hellman, hashing
(`256^(m-1) mod p` in [Rabin-Karp](../../stringmatching/rabinkarp/README.md)),
Fermat inverses (`a^(p-2) mod p`), primality tests. The same idea computes
matrix powers (Fibonacci in O(log n)).

## API

```go
const MaxModulus = 94_906_265
func FastPower(base, exp, mod int64) (int64, error) // ErrNegativeExponent, ErrModulusOutOfRange
```

## Usage

```go
fastpower.FastPower(3, 200, 13) // 9
```

## Common mistakes

* **Negative result** for a negative base: `%` keeps the sign in Go.
* **Returning 1 for `exp = 0` when `m = 1`**: the answer is 0.
* **Overflow** from not reducing after each multiplication.

## Related lessons

* [Modular inverse](../modularinverse/README.md), [GCD and LCM](../gcdlcm/README.md)
