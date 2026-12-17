# GCD and LCM (R)

File: [`gcd_lcm.R`](gcd_lcm.R) · functions `gcd(a, b)`, `lcm(a, b)`

## What it is
The greatest common divisor (largest number dividing both) and the least
common multiple (smallest positive number both divide) of two integers.

## How it works
**Euclid:** `gcd(a, b) = gcd(b, a mod b)` until `b = 0`; then `a` is the
answer. Work on absolute values so the result is never negative;
`gcd(a, 0) = |a|`, `gcd(0, 0) = 0`.

**LCM:** `|a| / gcd(a, b) · |b|` — divide first, so the intermediate value is
never larger than the result; `0` if either argument is 0 (which also avoids
dividing by `gcd(0, 0) = 0`).

## Complexity
| | Time | Space |
|---|---|---|
| `gcd` | O(log min(\|a\|, \|b\|)) | O(1) |
| `lcm` | O(log min(\|a\|, \|b\|)) | O(1) |

## When to use it
Reducing fractions, aligning periodic events (lcm of periods), modular
arithmetic (an inverse exists iff `gcd = 1`), grid and tiling problems.

## When not to
For the gcd of many numbers, fold `gcd` over them (`Reduce(gcd, xs)`).
For huge integers beyond 2^53 R doubles lose precision: use a big-integer
package.

## API
`gcd(a, b)` and `lcm(a, b)`: non-negative doubles; negatives allowed.
`tutorial_value_error` for non-whole or non-numeric arguments.

## Usage
```r
source("load_all.R")
gcd(12, 18)              # 6
gcd(-4, -6)              # 2
lcm(123456, 789012)      # 8117355456 (beyond 32-bit, still exact)
```

## Common mistakes
* A negative gcd from `%` of negatives in C-like languages.
* `a * b / gcd` overflowing 32-bit integers.
* Dividing by zero in `lcm(0, 0)`.

## How to run
[`gcd_lcm.R`](gcd_lcm.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/math/gcdlcm/gcd_lcm.R
```

## Related lessons
* [modularinverse](../modularinverse/README.md): extended Euclid.
* [fastpower](../fastpower/README.md), [sieve](../sieve/README.md).
