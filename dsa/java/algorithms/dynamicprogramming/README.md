# Dynamic programming

Dynamic programming (DP) solves a problem by combining answers to smaller versions of the same
problem and storing each answer so it is computed once. It applies when there are **overlapping
subproblems** (the same smaller question is asked many times) and **optimal substructure** (the
best answer is built from best answers to smaller questions). Two styles:

- **Top-down / memoisation**: write the natural recursion and cache results.
- **Bottom-up / tabulation**: fill a table from the smallest subproblems upward; no recursion,
  and often only the last row or two need to be kept.

Each problem lives in its own folder (`algorithms.dynamicprogramming.<folder>.<Class>`).

| Folder | Summary | Time | Space | Status |
|---|---|---|---|---|
| [fibonacci](fibonacci/README.md) | memoised and bottom-up F(n), exact up to F(92) | O(n) | O(n) / O(1) | done |
| [coinchange](coinchange/README.md) | fewest coins for an amount, or -1 | O(amount · coins) | O(amount) | done |
| [longestcommonsubsequence](longestcommonsubsequence/README.md) | LCS length of two strings | O(\|a\| · \|b\|) | O(\|a\| · \|b\|) | done |
| [knapsack](knapsack/README.md) | 0/1 knapsack maximum value | O(n · capacity) | O(capacity) | done |
| [longestincreasingsubsequence](longestincreasingsubsequence/README.md) | longest strictly increasing subsequence: length by patience sorting, canonical sequence by DP | O(n log n) / O(n²) | O(n) | done |
| [editdistance](editdistance/README.md) | minimum insert/delete/replace operations (Levenshtein) | O(\|a\| · \|b\|) | O(\|b\|) (two rows) | done |
| [matrixchainmultiplication](matrixchainmultiplication/README.md) | cheapest parenthesisation of a matrix product (smallest split on ties) | O(n³) | O(n²) | done |

Tests: `tests/unit/algorithms/dynamicprogramming/<folder>/`; the `dynamicprogramming.json`
fixture in `tests/regression/algorithms/DynamicProgrammingFixturesTest.java` (fibonacci, coin
change, LCS, knapsack) and `DynamicProgrammingMoreFixturesTest.java` (LIS, edit distance, matrix
chain); named bugs in `DynamicProgrammingNamedBugsTest.java`; brute-force cross-checks in
`tests/integration/AlgorithmsDynamicProgrammingBruteForceTest.java` and
`tests/integration/AlgorithmsMoreDynamicProgrammingBruteForceTest.java`.
