# Dynamic programming (R)

Solve a problem by combining answers to overlapping sub-problems, each computed once: top-down (memoization) or bottom-up (tabulation). Results are doubles, exact up to 2^53.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [fibonacci](fibonacci/README.md) | fib(n) both memoized top-down and bottom-up (`fibonacci`, `fibonacci_memo`, `fibonacci_bottom_up`) | O(n) time; O(n) / O(1) space | built |
| [knapsack](knapsack/README.md) | 0/1 knapsack, capacity walked downwards (`knapsack`) | O(n·W) time, O(W) space | built |
| [longestcommonsubsequence](longestcommonsubsequence/README.md) | LCS length of two strings (`lcs`) | O(\|a\|·\|b\|) | built |
| [longestincreasingsubsequence](longestincreasingsubsequence/README.md) | length of the longest strictly increasing subsequence (patience sorting, `lis_length`) and the canonical subsequence (`lis_sequence`) | O(n log n) / O(n²) | built |
| [editdistance](editdistance/README.md) | Levenshtein distance (insert, delete, substitute), two rolling rows (`edit_distance`) | O(\|a\|·\|b\|) time, O(\|b\|) space | built |
| [coinchange](coinchange/README.md) | fewest coins for an amount, or -1 (`coin_change`) | O(amount·#coins) time, O(amount) space | built |
| [matrixchainmultiplication](matrixchainmultiplication/README.md) | cheapest parenthesisation of a matrix product, smallest split on ties (`matrix_chain`) | O(n³) time, O(n²) space | built |

## Adding an algorithm here
Create `algorithms/dynamicprogramming/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_dynamicprogramming_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
