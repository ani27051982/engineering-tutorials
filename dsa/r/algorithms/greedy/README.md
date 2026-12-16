# Greedy algorithms (R)

Build a solution by always taking the locally best choice, when an exchange argument proves that this is also globally optimal.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [activityselection](activityselection/README.md) | most non-overlapping activities: earliest finish first, ties by (start, index); returns original indices (`activity_selection`) | O(n log n) | built |
| [fractionalknapsack](fractionalknapsack/README.md) | take items by value/weight ratio (exact cross-multiplication), splitting the last (`fractional_knapsack`) | O(n log n) | built |
| [huffmancoding](huffmancoding/README.md) | optimal prefix code; heap ordered by (frequency, creation number) (`huffman_codes`, `huffman_total_bits`) | O(n log n) | built |
| [jobsequencing](jobsequencing/README.md) | unit jobs with deadlines: highest profit first into the latest free slot (`job_sequencing`) | O(n log n + n·D) | built |

## Adding an algorithm here
Create `algorithms/greedy/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_greedy_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
