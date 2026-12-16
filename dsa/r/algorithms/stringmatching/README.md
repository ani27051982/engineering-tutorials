# String matching (R)

Find occurrences of a pattern in a text, or structure inside a string.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| naive | try every alignment | O(n·m) | coming |
| kmp | Knuth-Morris-Pratt with the failure (prefix) function | O(n + m) | coming |
| rabinkarp | rolling hash, verify on hash match | O(n + m) avg, O(n·m) worst | coming |
| zalgorithm | Z-array of longest prefix matches | O(n + m) | coming |
| manacher | longest palindromic substring | O(n) | coming |

Nothing is built here yet: this folder only reserves the category so
that lessons can be added without editing any shared file.

## Adding an algorithm here
Create `algorithms/stringmatching/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_stringmatching_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
