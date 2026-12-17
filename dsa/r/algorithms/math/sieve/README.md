# Sieve of Eratosthenes (R)

File: [`sieve.R`](sieve.R) · function `sieve(n)`

## What it is
All primes up to and including `n`, in ascending order.

## How it works
1. Mark every number `2..n` as prime.
2. For `p = 2, 3, ...` while `p · p <= n`: if `p` is still marked, cross out
   `p·p, p·p + p, ...` up to `n`. Starting at `p²` is enough: smaller
   multiples `k·p` with `k < p` were crossed out by `k`'s smallest prime.
3. The numbers still marked are the primes. In R the crossing-out is one
   vectorised assignment `is_prime[seq(p * p, n, by = p)] <- FALSE`.

## Complexity
| | Time | Space |
|---|---|---|
| `sieve` | O(n log log n) | O(n) |
| trial division of every number | O(n √n) | O(1) |

## When to use it
Many primality questions up to a bound, smallest-prime-factor tables for fast
factorisation, counting primes, number-theory exercises.

## When not to
A single large number: use trial division up to √n or Miller-Rabin. Primes up
to 10^9 or more: a segmented sieve (memory).

## API
`sieve(n)`: numeric vector of primes `<= n`; `numeric(0)` for `n < 2`
(negatives included, nothing allocated). `tutorial_value_error` for a
non-whole `n`.

## Usage
```r
source("load_all.R")
sieve(30)          # 2 3 5 7 11 13 17 19 23 29
length(sieve(1000))  # 168
```

## Common mistakes
* `< n` instead of `<= n`: `sieve(97)` would miss 97.
* Allocating a vector for a negative `n`.
* Crossing out from `2p` (correct but slower) or from `p` itself (wrong).

## How to run
[`sieve.R`](sieve.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/math/sieve/sieve.R
```

## Related lessons
* [gcdlcm](../gcdlcm/README.md), [modularinverse](../modularinverse/README.md):
  for a prime modulus every non-zero value has an inverse.
