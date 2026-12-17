# Sieve of Eratosthenes (Go)

Package `tutorials/dsa/algorithms/math/sieve`, file `sieve.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/math/sieve/demo
```

## What it is

All primes `<= n`, by crossing out multiples instead of testing each number.
`n < 2` (negatives included) gives `[]`.

## How it works

1. Mark `2..n` as candidates.
2. For `p = 2, 3, ...` while `p * p <= n`: if `p` is still unmarked it is
   prime, so cross out `p*p, p*p + p, ...` up to `n`.
3. Everything still unmarked is prime.

Why start at `p*p`: a smaller multiple `k*p` with `k < p` was crossed out
by a prime factor of `k`. Why stop at `sqrt(n)`: a composite `<= n` always
has a prime factor `<= sqrt(n)`.

## Complexity

| | Time | Space |
|---|---|---|
| trial division of every number | O(n sqrt(n)) | O(1) |
| `Sieve` | O(n log log n) | O(n) |

## When to use it

All primes up to a few hundred million, prime tables for factorisation,
counting primes. For one large number, test it directly (Miller-Rabin); for
ranges far from 0, use a segmented sieve.

## API

```go
func Sieve(n int) []int
```

## Usage

```go
sieve.Sieve(10) // [2 3 5 7]
```

## Common mistakes

* **Bound `< n`** excludes `n` itself (`Sieve(97)` must end with 97).
* **Allocating `n + 1` cells for negative `n`**: return early instead.
* **Starting at `2*p`**: correct but slower.

## Related lessons

* [GCD and LCM](../gcdlcm/README.md), [Fast power](../fastpower/README.md)
