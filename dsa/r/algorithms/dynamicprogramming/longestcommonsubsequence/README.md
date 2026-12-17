# Longest common subsequence (R)

File: [`lcs.R`](lcs.R) · function `lcs(a, b)`

## What it is
The length of the longest sequence of characters that appears in both
strings in the same order, not necessarily next to each other.
`lcs("abcde", "ace") = 3` ("ace").

## How it works
1. `dp[i, j]` = LCS length of the first `i` characters of `a` and the first
   `j` characters of `b`. Row and column 0 (the empty prefix) are 0.
2. If `a[i] == b[j]`, the pair extends the diagonal: `dp[i, j] = dp[i-1, j-1] + 1`.
3. Otherwise drop one character from either string and keep the better:
   `dp[i, j] = max(dp[i-1, j], dp[i, j-1])`.
4. The answer is `dp[|a|, |b|]`.

## Complexity
O(|a| · |b|) time and space (O(min(|a|, |b|)) space is possible with two rows).

## When to use it
`diff` tools, version control merges, DNA sequence alignment, measuring
similarity of two sequences.

## API
`lcs(a, b)`: length for two single strings; anything else →
`tutorial_value_error`.

## Usage
```r
source("load_all.R")
lcs("abcde", "ace")         # 3
lcs("AGGTAB", "GXTXAYB")    # 4
```

## Common mistakes
* Confusing subsequence with substring (contiguous); that is a different DP.
* Forgetting the extra empty-prefix row and column, which shifts every index.
* In R, `matrix` positions are 1-based: `dp[i + 1, j + 1]` answers prefixes `(i, j)`.

## How to run
[`lcs.R`](lcs.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/dynamicprogramming/longestcommonsubsequence/lcs.R
```
