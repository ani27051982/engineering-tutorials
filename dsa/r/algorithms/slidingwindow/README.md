# Sliding window (R)

Keep a window over a sequence and update its summary incrementally as it slides, instead of recomputing every window.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| maxsumsubarray | largest sum of a window of size k | O(n) | coming |
| longestsubstringwithoutrepeats | longest substring with all-distinct characters | O(n) | coming |
| minimumwindowsubstring | shortest window containing all characters of a pattern | O(n + m) | coming |

Nothing is built here yet: this folder only reserves the category so
that lessons can be added without editing any shared file.

## Adding an algorithm here
Create `algorithms/slidingwindow/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_slidingwindow_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
