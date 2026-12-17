# Longest common subsequence (Go)

Package `tutorials/dsa/algorithms/dynamicprogramming/longestcommonsubsequence`,
file `lcs.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/dynamicprogramming/longestcommonsubsequence/demo
```

## What it is

The length of the longest sequence of characters that appears in both
strings in the same order, not necessarily contiguously. "ace" is a
subsequence of "abcde"; LCS("AGGTAB", "GXTXAYB") = 4 ("GTAB").

## How it works

1. Convert both strings to runes, so multi-byte UTF-8 characters count as one.
2. `dp[i][j]` = LCS of the first `i` runes of `a` and first `j` runes of `b`.
   Row 0 and column 0 are 0 (an empty prefix has nothing in common).
3. If `a[i-1] == b[j-1]`: `dp[i][j] = dp[i-1][j-1] + 1` (the match extends
   the LCS). Otherwise `dp[i][j] = max(dp[i-1][j], dp[i][j-1])` (drop the
   last character of one string).
4. The answer is `dp[len(a)][len(b)]`.

## Complexity

O(len(a) * len(b)) time and space. Only the previous row is ever read, so
two rows (O(min(len(a), len(b))) space) are enough if you only need the
length.

## When to use it

`diff` tools and version control, DNA and protein alignment, plagiarism
detection, the base of edit distance.

## API

```go
func LCS(a, b string) int // compares runes, not bytes
```

## Usage

```go
longestcommonsubsequence.LCS("kitten", "sitting") // 4
```

## Common mistakes

* **Confusing subsequence with substring** (which must be contiguous and
  uses a different recurrence).
* **Comparing bytes** when the input may hold multi-byte UTF-8 characters.
* **Off-by-one between `dp` indices and string indices** (`dp[i]` refers to
  `a[i-1]`).
