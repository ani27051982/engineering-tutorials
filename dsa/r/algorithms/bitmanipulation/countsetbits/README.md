# Count set bits (R)

File: [`count_set_bits.R`](count_set_bits.R) · function `count_set_bits(n)`

## What it is
The number of 1 bits in the binary form of `n` (population count, Hamming
weight). `255 = 11111111₂` has 8.

## How it works
Kernighan's trick: `n & (n − 1)` clears the lowest set bit (the subtraction
turns that bit off and the zeros below it on, the AND removes them again).
Repeat until `n` is 0 and count the steps: one step per set bit.
The range `0 <= n < 2^31` is checked first, because R's `bitwAnd()` works on
32-bit signed integers.

## Complexity
| | Time | Space |
|---|---|---|
| `count_set_bits` | O(number of set bits) ≤ 31 | O(1) |
| shift and test every bit | O(number of bits) | O(1) |

## When to use it
Hamming distance (`count_set_bits(bitwXor(a, b))`), the size of a subset
stored as a bit mask, parity checks, chess bitboards.

## When not to
For whole vectors in R, `sum(as.integer(intToBits(n)))` or a lookup table
is shorter; CPUs have a `popcount` instruction used by compiled languages.

## API
`count_set_bits(n)`: the count as a double. `tutorial_value_error` unless `n`
is a whole number with `0 <= n < 2^31`.

## Usage
```r
source("load_all.R")
count_set_bits(255)        # 8
count_set_bits(2^31 - 1)   # 31
```

## Common mistakes
* Negative input with an arithmetic right shift never reaches 0 (infinite loop);
  this lesson rejects negatives up front.
* Passing doubles above 2^31 to `bitwAnd()` in R (NA with a warning).

## How to run
[`count_set_bits.R`](count_set_bits.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/bitmanipulation/countsetbits/count_set_bits.R
```

## Related lessons
* [poweroftwo](../poweroftwo/README.md): the same `n & (n − 1)` trick.
* [bitmasksubsets](../bitmasksubsets/README.md): subset sizes are popcounts.
