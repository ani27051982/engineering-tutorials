# Searching (R)

Find a value or a position. Positions are 0-based and `-1` means not found, as in the other five languages.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [linearsearch](linearsearch/README.md) | check every element from the left (`linear_search`) | O(n) | built |
| [binarysearch](binarysearch/README.md) | halve a sorted window: binary_search (leftmost), lower_bound, search_rotated (`binary_search`, `lower_bound`, `search_rotated`) | O(log n) | built |
| [jumpsearch](jumpsearch/README.md) | jump ahead in √n blocks, then scan one block (`jump_search`) | O(√n) | built |
| [interpolationsearch](interpolationsearch/README.md) | guess the position from the value range (`interpolation_search`) | O(log log n) avg on uniform data, O(n) worst | built |
| [exponentialsearch](exponentialsearch/README.md) | double the bound until it passes the target, then binary search (`exponential_search`) | O(log i) for target position i | built |
| [ternarysearch](ternarysearch/README.md) | find the peak of a unimodal vector by thirds (`ternary_search`) | O(log n) | built |
| [binarysearchonanswer](binarysearchonanswer/README.md) | binary search over candidate answers with a monotone test (`integer_sqrt`, `ship_within_days`, `min_eating_speed`) | O(log range) tests | built |

The four sorted searches (`binary_search`, `jump_search`,
`interpolation_search`, `exponential_search`) all return the LEFTMOST index
of the target in an ascending vector with duplicates, so they are
interchangeable; `tests/integration/test-algorithms_searching_sortedsearches.R`
checks that they agree.

## Adding an algorithm here
Create `algorithms/searching/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_searching_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
