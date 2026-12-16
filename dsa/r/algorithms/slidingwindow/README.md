# Sliding window (R)

Keep a window over a sequence and update its summary incrementally as it slides, instead of recomputing every window.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [maxsumsubarray](maxsumsubarray/README.md) | largest sum of a window of exactly k elements (`max_sum_subarray`) | O(n) | built |
| [longestsubstringwithoutrepeats](longestsubstringwithoutrepeats/README.md) | longest substring with all-distinct characters, leftmost on ties (`longest_substring_without_repeats`) | O(n) | built |
| [minimumwindowsubstring](minimumwindowsubstring/README.md) | shortest window containing all characters of a pattern, with multiplicity (`minimum_window_substring`) | O(n + m) | built |

## Adding an algorithm here
Create `algorithms/slidingwindow/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_slidingwindow_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
