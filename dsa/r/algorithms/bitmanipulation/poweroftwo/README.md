# Power of two (R)

File: [`is_power_of_two.R`](is_power_of_two.R) · function `is_power_of_two(n)`

## What it is
Is `n` a power of two (1, 2, 4, 8, ...)? One bit operation answers it.

## How it works
A power of two has exactly one set bit; `n − 1` turns that bit off and all
lower bits on, so `n & (n − 1) == 0` exactly for powers of two **and for 0**.
So: return FALSE when `n <= 0`, otherwise test `bitwAnd(n, n − 1) == 0`.
Checking `n > 0` first also keeps `−2^31` (NA as an R integer) away from
`bitwAnd()`.

## Complexity
| | Time | Space |
|---|---|---|
| `is_power_of_two` | O(1) | O(1) |

## When to use it
Checking buffer and hash-table sizes (so `x %% size` can be `x & (size − 1)`),
FFT lengths, validating alignment.

## When not to
For doubles that are not whole numbers, or numbers beyond 32 bits in R, use
`log2(n) == floor(log2(n))` with care, or integer arithmetic in a language
with 64-bit integers.

## API
`is_power_of_two(n)`: TRUE or FALSE for any whole number in
`[−2^31, 2^31 − 1]`; `tutorial_value_error` for anything else.

## Usage
```r
source("load_all.R")
is_power_of_two(1024)   # TRUE
is_power_of_two(0)      # FALSE
is_power_of_two(-8)     # FALSE
```

## Common mistakes
* Testing `n & (n − 1) == 0` alone: 0 passes.
* Operator precedence in C, Java, JS, Go: `n & (n - 1) == 0` parses as
  `n & ((n - 1) == 0)`; write `(n & (n - 1)) == 0`.

## How to run
[`is_power_of_two.R`](is_power_of_two.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/bitmanipulation/poweroftwo/is_power_of_two.R
```

## Related lessons
* [countsetbits](../countsetbits/README.md): a power of two has popcount 1.
* [fastpower](../../math/fastpower/README.md): reads the exponent bit by bit.
