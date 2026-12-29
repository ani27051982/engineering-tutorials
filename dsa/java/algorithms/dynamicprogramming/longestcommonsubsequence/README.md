# Longest common subsequence (`LongestCommonSubsequence`)

The length of the longest sequence of characters that appears in both strings **in order** but
not necessarily next to each other. `"ace"` is a subsequence of `"abcde"`; `"aec"` is not.

## How it works
1. `dp[i][j]` = LCS length of the first `i` characters of `a` and the first `j` of `b`. Row and
   column 0 (an empty prefix) are 0.
2. If `a[i-1] == b[j-1]`, that character extends the best common subsequence of the shorter
   prefixes: `dp[i][j] = dp[i-1][j-1] + 1`.
3. Otherwise one of the two last characters is not used: `dp[i][j] = max(dp[i-1][j], dp[i][j-1])`.
4. The answer is `dp[|a|][|b|]`.

## Complexity
| Time | Space |
|---|---|
| O(\|a\| · \|b\|) | O(\|a\| · \|b\|) (two rows suffice if only the length is needed) |

## When to use it
- `diff` tools and version control (the lines both files share), DNA sequence comparison,
  plagiarism detection.
- For "how many edits to turn a into b" use [edit distance](../editdistance/README.md).

## Usage
```java
import algorithms.dynamicprogramming.longestcommonsubsequence.LongestCommonSubsequence;

LongestCommonSubsequence.lcs("abcde", "ace");      // 3
LongestCommonSubsequence.lcs("AGGTAB", "GXTXAYB"); // 4 ("GTAB")
```

## Common mistakes
- Confusing subsequence with substring (contiguous): the longest common substring resets to 0
  on a mismatch instead of taking the max.
- Off-by-one between string indices (0-based) and table indices (1-based because of the empty
  prefix row).

## How to run
`LongestCommonSubsequence` has a `main` that demonstrates this lesson and prints each step. From
the repository root:
```bash
cd dsa/java
make run CLASS=algorithms.dynamicprogramming.longestcommonsubsequence.LongestCommonSubsequence
# or, without make:
mvn -q compile && java -cp target/classes algorithms.dynamicprogramming.longestcommonsubsequence.LongestCommonSubsequence
```
