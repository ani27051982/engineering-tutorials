# Divide and conquer (R)

Split a problem into independent sub-problems, solve them recursively, combine the answers.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [mergesort](mergesort/README.md) | merge sort framed as counting inversions (`merge_sort_count_inversions`) | O(n log n) | built |
| [quickselect](quickselect/README.md) | k-th smallest (1-based) by three-way partitioning (`quickselect`) | O(n) avg, O(n²) worst | built |
| [closestpair](closestpair/README.md) | squared distance of the closest pair of points (`closest_pair`) | O(n log n) | built |
| [strassen](strassen/README.md) | matrix product with 7 recursive half-size products (`strassen`) | O(n^2.81) | built |

## Adding an algorithm here
Create `algorithms/divideandconquer/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_divideandconquer_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
