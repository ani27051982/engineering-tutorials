# String matching (R)

Find occurrences of a pattern in a text, or structure inside a string. The four searches share one contract: 0-based start positions, overlapping matches included, empty pattern is an error.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [naive](naive/README.md) | try every alignment (`naive_search`) | O(n·m) | built |
| [kmp](kmp/README.md) | Knuth-Morris-Pratt with the prefix function (`prefix_function`, `kmp_search`) | O(n + m) | built |
| [rabinkarp](rabinkarp/README.md) | rolling hash mod 1e9+7, verify on hash match (`rabin_karp_hash`, `rabin_karp_search`) | O(n + m) avg, O(n·m) worst | built |
| [zalgorithm](zalgorithm/README.md) | Z-array of longest prefix matches; search without a separator (`z_array`, `z_search`) | O(n + m) | built |
| [manacher](manacher/README.md) | longest palindromic substring, leftmost on ties (`manacher`) | O(n) | built |

## Adding an algorithm here
Create `algorithms/stringmatching/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_stringmatching_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
