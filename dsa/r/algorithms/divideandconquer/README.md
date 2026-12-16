# Divide and conquer (R)

Split a problem into independent sub-problems, solve them recursively, combine the answers.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| mergesort | merge sort framed as counting inversions | O(n log n) | coming |
| quickselect | k-th smallest element by partitioning | O(n) avg, O(n²) worst | coming |
| closestpair | closest pair of points in the plane | O(n log n) | coming |
| strassen | matrix multiplication with 7 recursive products | O(n^2.81) | coming |

Nothing is built here yet: this folder only reserves the category so
that lessons can be added without editing any shared file.

## Adding an algorithm here
Create `algorithms/divideandconquer/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_divideandconquer_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
