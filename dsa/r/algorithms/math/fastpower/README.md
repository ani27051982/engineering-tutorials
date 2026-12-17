# Fast modular exponentiation (R)

File: [`fast_power.R`](fast_power.R) · function `fast_power(base, exp, mod)`

## What it is
`base^exp mod mod` with O(log exp) multiplications (square-and-multiply),
without ever computing the huge number `base^exp`.

## How it works
1. Normalise the base into `[0, mod)` (a negative base too); result = `1 %% mod`.
2. While `exp > 0`: if the lowest bit of `exp` is 1, `result = result · b mod m`;
   then `b = b · b mod m` and `exp = exp %/% 2`.
3. Every product is reduced at once, so values never exceed `(mod − 1)²`.
R note: R has no 64-bit integers, so products are doubles, exact while
`(mod − 1)² < 2^53`, hence the limit `mod <= 94,906,265`.

## Complexity
| | Time | Space |
|---|---|---|
| `fast_power` | O(log exp) | O(1) |
| repeated multiplication | O(exp) | O(1) |

## When to use it
Modular arithmetic in hashing and cryptography (RSA, Diffie-Hellman),
Fermat inverses (`a^(p−2) mod p`), primality tests, matrix powers for
linear recurrences (same idea with matrices).

## When not to
Moduli above ~9.5·10^7 in R doubles (products would round): use a big-integer
package or a language with 64/128-bit integers.

## API
`fast_power(base, exp, mod)`: the result in `[0, mod)`; `exp = 0` gives
`1 %% mod`, so `0^0 = 1` and anything mod 1 is 0. `tutorial_value_error`
for `exp < 0`, `mod < 1`, `mod > 94906265`, or non-whole arguments.

## Usage
```r
source("load_all.R")
fast_power(2, 10, 1000)               # 24
fast_power(-2, 3, 5)                  # 2
fast_power(123456789, 987654321, 1000003)  # 943623
```

## Common mistakes
* A negative result for a negative base (C-like `%`).
* Returning 1 instead of 0 when `mod = 1` and `exp = 0`.
* In R: integer inputs multiplied as 32-bit integers overflow to NA, so
  convert to doubles first.

## How to run
[`fast_power.R`](fast_power.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/math/fastpower/fast_power.R
```

## Related lessons
* [modularinverse](../modularinverse/README.md): Fermat's inverse uses this.
* [poweroftwo](../../bitmanipulation/poweroftwo/README.md): reading numbers bit by bit.
