# Single number (XOR) (R)

File: [`single_number.R`](single_number.R) · function `single_number(nums)`

## What it is
Every value appears exactly twice except one; find it in O(n) time and O(1)
extra space.

## How it works
XOR is associative and commutative, `x ⊕ x = 0` and `x ⊕ 0 = x`. XOR all
values together starting from 0: each pair cancels and the single value is
left.

R note: `bitwXor()` works on 32-bit signed integers and the bit pattern of
`−2^31` is `NA` in R. XOR-ing two valid inputs can produce that pattern
(`−1 ⊕ (2^31 − 1)`), so the code XORs the high and low 16-bit halves
separately and rebuilds the signed value at the end.

## Complexity
| | Time | Space |
|---|---|---|
| `single_number` | O(n) | O(1) |
| counting with a hash map | O(n) | O(n) |

## When to use it
Finding the odd one out, parity of a stream, the "missing number" puzzle
(XOR of 0..n with the values), simple checksums.

## When not to
If the precondition does not hold (values appearing three times, or two
singles), XOR alone gives garbage: use counting, or the bit-count-mod-3 and
split-by-a-set-bit variants.

## API
`single_number(nums)`: the single value. The precondition is not checked.
`tutorial_value_error` for an empty input or values that are not whole
numbers in `[−(2^31 − 1), 2^31 − 1]`.

## Usage
```r
source("load_all.R")
single_number(c(4, 1, 2, 1, 2))     # 4
single_number(c(-1, -1, -2147483647))  # -2147483647
```

## Common mistakes
* Starting the accumulator at the first element and then XOR-ing it again.
* In R: XOR-ing 32-bit integers directly can hit the NA pattern.

## How to run
[`single_number.R`](single_number.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/bitmanipulation/singlenumber/single_number.R
```

## Related lessons
* [countsetbits](../countsetbits/README.md), [poweroftwo](../poweroftwo/README.md).
