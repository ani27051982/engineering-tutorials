# Bit manipulation (R)

Use the binary representation of integers directly (in R via `bitwAnd`, `bitwOr`, `bitwXor`, `bitwShiftL`, `bitwShiftR` on 32-bit integers).

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| countsetbits | number of 1 bits (Kernighan's trick) | O(set bits) | coming |
| poweroftwo | is n a power of two? (n & (n - 1) == 0) | O(1) | coming |
| singlenumber | the element that appears once, by XOR | O(n) time, O(1) space | coming |
| bitmasksubsets | enumerate subsets as bit masks | O(n·2ⁿ) | coming |

Nothing is built here yet: this folder only reserves the category so
that lessons can be added without editing any shared file.

## Adding an algorithm here
Create `algorithms/bitmanipulation/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_bitmanipulation_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
