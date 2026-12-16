# Dynamic programming (Go)

Dynamic programming (DP) solves a problem by combining answers to smaller
versions of the same problem, computing each smaller answer only once. It
applies when a problem has **overlapping subproblems** and **optimal
substructure**. Two styles: top-down (memoisation) and bottom-up
(tabulation); `fibonacci/` shows both. Each algorithm is its own package.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Fibonacci | [`fibonacci/`](fibonacci/README.md) | F(n), memoised and bottom-up | O(n) | O(n) / O(1) |
| 0/1 knapsack | [`knapsack/`](knapsack/README.md) | best value within a weight limit, each item once | O(n * capacity) | O(capacity) |
| Longest common subsequence | [`longestcommonsubsequence/`](longestcommonsubsequence/README.md) | length of the LCS of two strings (runes) | O(len(a) * len(b)) | O(len(a) * len(b)) |
| Longest increasing subsequence | [`longestincreasingsubsequence/`](longestincreasingsubsequence/README.md) | length by patience sorting; canonical strictly increasing subsequence | O(n log n) / O(n^2) | O(n) |
| Edit distance | [`editdistance/`](editdistance/README.md) | Levenshtein distance: insert, delete, substitute cost 1 | O(len(a) * len(b)) | O(len(b)) |
| Coin change | [`coinchange/`](coinchange/README.md) | fewest coins for an amount, or -1 | O(amount * coins) | O(amount) |
| Matrix chain multiplication | [`matrixchainmultiplication/`](matrixchainmultiplication/README.md) | cheapest multiplication order and its parenthesisation (smallest split on ties) | O(n^3) | O(n^2) |
