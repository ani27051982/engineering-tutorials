# Searching

Each algorithm has its own folder with code and a README. All binary-search
style searches require **sorted** input.

| Algorithm | Status | One line | Time | Extra space |
|---|---|---|---|---|
| [linearsearch](linearsearch/README.md) | ready | `linear_search`: check every element in turn, first index or -1 | O(n) | O(1) |
| [binarysearch](binarysearch/README.md) | ready | `binary_search` (leftmost index or -1), `lower_bound`, `search_rotated` | O(log n) | O(1) |
| jumpsearch | coming | jump ahead in blocks of √n, then scan one block | O(√n) | O(1) |
| interpolationsearch | coming | guess the position from the value (uniformly spread data) | O(log log n) avg, O(n) worst | O(1) |
| exponentialsearch | coming | double the bound until it passes the target, then binary search | O(log i) | O(1) |
| ternarysearch | coming | find the peak of a unimodal function by thirds | O(log n) | O(1) |
| [binarysearchonanswer](binarysearchonanswer/README.md) | ready | `integer_sqrt`: binary search over candidate answers with a monotone predicate | O(log n) | O(1) |

`i` = position of the target.

## Usage
```python
from algorithms.searching.binarysearch import binary_search
from algorithms.searching.linearsearch import linear_search

assert binary_search([1, 2, 2, 3], 2) == 1
assert linear_search([4, 2, 9], 9) == 2
```
