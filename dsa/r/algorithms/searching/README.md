# Searching (R)

Find a value or a position. Positions are 0-based and `-1` means not found, as in the other five languages.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [linearsearch](linearsearch/README.md) | check every element from the left (`linear_search`) | O(n) | built |
| [binarysearch](binarysearch/README.md) | halve a sorted window: binary_search (leftmost), lower_bound, search_rotated (`binary_search`, `lower_bound`, `search_rotated`) | O(log n) | built |
| jumpsearch | jump ahead in √n blocks, then scan one block | O(√n) | coming |
| interpolationsearch | guess the position from the value range | O(log log n) avg on uniform data, O(n) worst | coming |
| exponentialsearch | double the bound until it passes the target, then binary search | O(log i) for target position i | coming |
| ternarysearch | find the peak of a unimodal function by thirds | O(log n) | coming |
| [binarysearchonanswer](binarysearchonanswer/README.md) | binary search over candidate answers with a monotone test (integer_sqrt) (`integer_sqrt`) | O(log range) | built |

## Adding an algorithm here
Create `algorithms/searching/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_searching_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
