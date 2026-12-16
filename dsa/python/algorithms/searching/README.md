# Searching

Each algorithm has its own folder with code and a README. All searches except
`linear_search` require **sorted** (ascending) input, or a unimodal list for
ternary search. The sorted searches return the **leftmost** index of the
target, or `-1`.

| Algorithm | Status | One line | Time | Extra space |
|---|---|---|---|---|
| [linearsearch](linearsearch/README.md) | ready | `linear_search`: check every element in turn, first index or -1 | O(n) | O(1) |
| [binarysearch](binarysearch/README.md) | ready | `binary_search` (leftmost index or -1), `lower_bound`, `search_rotated` | O(log n) | O(1) |
| [jumpsearch](jumpsearch/README.md) | ready | `jump_search`: jump ahead in blocks of √n, then scan one block | O(√n) | O(1) |
| [interpolationsearch](interpolationsearch/README.md) | ready | `interpolation_search`: guess the position from the value (uniformly spread data) | O(log log n) avg, O(n) worst | O(1) |
| [exponentialsearch](exponentialsearch/README.md) | ready | `exponential_search`: double the bound until it passes the target, then binary search | O(log i) | O(1) |
| [ternarysearch](ternarysearch/README.md) | ready | `ternary_search`: index of the peak of a strictly unimodal list, by thirds | O(log n) | O(1) |
| [binarysearchonanswer](binarysearchonanswer/README.md) | ready | `integer_sqrt`, `ship_within_days`, `min_eating_speed`: binary search over candidate answers | O(log range) predicate calls | O(1) |

`i` = position of the target.

## Usage
```python
from algorithms.searching.binarysearch import binary_search
from algorithms.searching.exponentialsearch import exponential_search
from algorithms.searching.jumpsearch import jump_search
from algorithms.searching.linearsearch import linear_search

assert binary_search([1, 2, 2, 3], 2) == jump_search([1, 2, 2, 3], 2) == exponential_search([1, 2, 2, 3], 2) == 1
assert linear_search([4, 2, 9], 9) == 2
```
