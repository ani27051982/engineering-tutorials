# Bit manipulation (R)

Use the binary representation of integers directly (in R via `bitwAnd`, `bitwOr`, `bitwXor`, `bitwShiftL`, `bitwShiftR` on 32-bit integers; `-2^31` is NA there, which the lessons work around).

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [countsetbits](countsetbits/README.md) | number of 1 bits, Kernighan's trick (`count_set_bits`) | O(set bits) | built |
| [poweroftwo](poweroftwo/README.md) | is n a power of two? n > 0 and n & (n - 1) == 0 (`is_power_of_two`) | O(1) | built |
| [singlenumber](singlenumber/README.md) | the element that appears once, by XOR (`single_number`) | O(n) time, O(1) space | built |
| [bitmasksubsets](bitmasksubsets/README.md) | enumerate subsets as bit masks 0..2ⁿ-1 (`bitmask_subsets`) | O(n·2ⁿ) | built |

## Adding an algorithm here
Create `algorithms/bitmanipulation/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_bitmanipulation_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
