# Dynamic programming

Dynamic programming (DP) applies when a problem has **optimal substructure**
(the answer is built from answers to smaller sub-problems) and **overlapping
sub-problems** (the same smaller problem appears again and again). Solve each
sub-problem once and store it: top-down with a cache (memoization) or bottom-up
with a table (tabulation).

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Fibonacci | [fibonacci](fibonacci/README.md) | memoized and bottom-up, exact up to fib(78) | O(n) | O(n) / O(1) |
| 0/1 knapsack | [knapsack](knapsack/README.md) | 1-D table, capacities scanned downward | O(n * W) | O(W) |
| Longest common subsequence | [longestcommonsubsequence](longestcommonsubsequence/README.md) | `lcs(a, b)`: diagonal + 1 on match, else max | O(\|a\| \|b\|) | O(\|a\| \|b\|) |
| Longest increasing subsequence | [longestincreasingsubsequence](longestincreasingsubsequence/README.md) | `lisLength` by patience sorting; `lisSequence` canonical by index | O(n log n) / O(n^2) | O(n) |
| Edit distance | [editdistance](editdistance/README.md) | Levenshtein: insert / delete / substitute, two rows | O(\|a\| \|b\|) | O(\|b\|) |
| Coin change | [coinchange](coinchange/README.md) | fewest coins, `-1` if impossible | O(amount * coins) | O(amount) |
| Matrix chain multiplication | [matrixchainmultiplication](matrixchainmultiplication/README.md) | `matrixChain`: interval DP, smallest split on ties | O(n^3) | O(n^2) |
