# Modular inverse (R)

File: [`mod_inverse.R`](mod_inverse.R) · function `mod_inverse(a, m)`

## What it is
The `x` in `[1, m)` with `a · x ≡ 1 (mod m)`: "division" in modular
arithmetic. It exists exactly when `gcd(a, m) = 1`.

## How it works
Extended Euclid on `(a mod m, m)`: alongside each remainder `r`, keep a
coefficient `s` with `s · a ≡ r (mod m)`.
1. Start with `(old_r, r) = (a mod m, m)`, `(old_s, s) = (1, 0)`.
2. Repeat `q = old_r %/% r`, `(old_r, r) = (r, old_r − q·r)`,
   `(old_s, s) = (s, old_s − q·s)` until `r = 0`.
3. Now `old_r = gcd(a, m)`. If it is not 1 there is no inverse (error);
   otherwise the inverse is `old_s mod m` (the coefficient can be negative).
When `m` is prime, `fast_power(a, m − 2, m)` gives the same answer (Fermat).

## Complexity
| | Time | Space |
|---|---|---|
| `mod_inverse` | O(log m) | O(1) |

## When to use it
Division modulo a prime (combinatorics `n choose k mod p`), RSA key
generation, the Chinese remainder theorem, solving linear congruences.

## When not to
Many inverses modulo the same prime: compute them all in O(n) with the
`inv[i] = −(p %/% i) · inv[p mod i]` recurrence.

## API
`mod_inverse(a, m)`: the inverse in `[1, m)`; a negative `a` is reduced
first. `tutorial_value_error` for `m < 2`, `gcd(a, m) != 1` (including
`a ≡ 0`), or non-whole arguments.

## Usage
```r
source("load_all.R")
mod_inverse(3, 11)    # 4   (3 * 4 = 12 = 1 mod 11)
mod_inverse(-3, 11)   # 7
mod_inverse(2, 4)     # error: gcd is 2
```

## Common mistakes
* Returning a negative coefficient without normalising (`-4` instead of 7).
* Returning 0 or 1 instead of failing when no inverse exists.

## How to run
[`mod_inverse.R`](mod_inverse.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/math/modularinverse/mod_inverse.R
```

## Related lessons
* [gcdlcm](../gcdlcm/README.md): plain Euclid.
* [fastpower](../fastpower/README.md): Fermat's little theorem.
