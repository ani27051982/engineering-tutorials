# Dynamic programming (Rust)

Dynamic programming (DP) applies when a problem splits into **overlapping subproblems** with
**optimal substructure**: the best answer is built from best answers to smaller versions. Store
each subproblem's answer so it is computed once, either top-down (recursion + memo) or bottom-up
(fill a table from the smallest case). Each algorithm has its own folder.

| Folder | Functions | One-line summary | Time | Space | Status |
|---|---|---|---|---|---|
| [`fibonacci/`](fibonacci/README.md) | `fibonacci_memo`, `fibonacci_bottom_up`, `fibonacci` | the first DP example, both styles | O(n) | O(n) memo / O(1) | built |
| [`knapsack/`](knapsack/README.md) | `knapsack` | 0/1 knapsack: best value within a capacity, each item once | O(items × capacity) | O(capacity) | built |
| [`longestcommonsubsequence/`](longestcommonsubsequence/README.md) | `lcs` | length of the longest common subsequence of two strings | O(m × n) | O(m × n) | built |
| [`longestincreasingsubsequence/`](longestincreasingsubsequence/README.md) | `lis_length`, `lis_sequence` | longest strictly increasing subsequence: length by patience sorting, canonical sequence by DP | O(n log n) / O(n²) | O(n) | built |
| [`editdistance/`](editdistance/README.md) | `edit_distance` | fewest inserts, deletes and substitutions (Levenshtein) | O(m × n) | O(n) (two rows) | built |
| [`coinchange/`](coinchange/README.md) | `coin_change` | fewest coins that make an amount | O(amount × coins) | O(amount) | built |
| [`matrixchainmultiplication/`](matrixchainmultiplication/README.md) | `matrix_chain` | cheapest parenthesisation of a matrix product (interval DP) | O(n³) | O(n²) | built |
