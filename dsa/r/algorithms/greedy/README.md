# Greedy algorithms (R)

Build a solution by always taking the locally best choice, when an exchange argument proves that this is also globally optimal.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| activityselection | most non-overlapping intervals: pick the earliest finish | O(n log n) | coming |
| fractionalknapsack | take items by value/weight ratio, splitting the last | O(n log n) | coming |
| huffmancoding | optimal prefix code by merging the two rarest symbols | O(n log n) | coming |
| jobsequencing | schedule unit jobs with deadlines for maximum profit | O(n log n) to O(n²) | coming |

Nothing is built here yet: this folder only reserves the category so
that lessons can be added without editing any shared file.

## Adding an algorithm here
Create `algorithms/greedy/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_greedy_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
