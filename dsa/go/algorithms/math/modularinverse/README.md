# Modular inverse (Go)

Package `tutorials/dsa/algorithms/math/modularinverse`, file `mod_inverse.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/math/modularinverse/demo
```

## What it is

The number `x` in `[1, m)` with `a * x ≡ 1 (mod m)`: "division by `a`"
in modular arithmetic. `3^-1 mod 11 = 4` because `3 * 4 = 12 ≡ 1`. It
exists exactly when `gcd(a, m) = 1`.

## How it works

Extended Euclid on `(m, a mod m)`:

1. Reduce `a` into `[0, m)` (a negative `a` included).
2. Run Euclid's remainders `oldR, r` and, alongside, coefficients
   `oldT, t` with the invariant `remainder ≡ a * coefficient (mod m)`;
   start with `(m, 0)` and `(a, 1)`.
3. Each step: `q = oldR / r`, then `(oldR, r) = (r, oldR - q*r)` and
   `(oldT, t) = (t, oldT - q*t)`.
4. When `r = 0`, `oldR` is `gcd(a, m)`. If it is not 1 there is no inverse.
   Otherwise `oldT` is the inverse, possibly negative: return
   `((oldT % m) + m) % m`.

## Complexity

| | Time | Space |
|---|---|---|
| `ModInverse` | O(log m) | O(1) |

For a prime `m`, Fermat's little theorem gives the same answer as
`a^(m-2) mod m` with [fast power](../fastpower/README.md), also O(log m).

## When to use it

Dividing under a modulus (combinatorics `n! / k!` mod p), RSA key
generation, the Chinese remainder theorem, solving `a*x ≡ b (mod m)`.

## API

```go
func ModInverse(a, m int64) (int64, error) // ErrModulusTooSmall, ErrNotInvertible
```

## Usage

```go
modularinverse.ModInverse(-3, 11) // 7
```

## Common mistakes

* **Returning a negative coefficient**: `-3 mod 11` must give 7, not -4.
* **Returning 0 or 1 when no inverse exists** (`2 mod 4`) instead of failing.
* **Normalising with `((a % m) + m) % m`**: the sum overflows `int64` once `m`
  is above 2^62. Add `m` only when the remainder is negative.
* **Using Fermat with a non-prime modulus.**

## Related lessons

* [GCD and LCM](../gcdlcm/README.md), [Fast power](../fastpower/README.md)
