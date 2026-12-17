# Longest common subsequence (LCS)

## What it is
The length of the longest sequence of characters that appears in both strings
in the same order, not necessarily contiguously. `"ace"` is a subsequence of
`"abcde"`.

```python
lcs(a: str, b: str) -> int
```

## How it works
1. `table[i][j]` = LCS length of the prefixes `a[:i]` and `b[:j]`. Row 0 and
   column 0 are 0 (an empty prefix has nothing in common).
2. Fill the table row by row:
   * if `a[i-1] == b[j-1]`, the last characters match: `table[i][j] = table[i-1][j-1] + 1`;
   * otherwise drop one last character: `table[i][j] = max(table[i-1][j], table[i][j-1])`.
3. The answer is `table[len(a)][len(b)]`. Walking back from that cell along the
   choices made recovers an actual subsequence.

## Complexity
O(len(a) · len(b)) time and space. (Only the length is needed here, so two rows
would suffice: O(min(len(a), len(b))) space.)

## When to use it
* `diff` tools and version control (lines instead of characters).
* DNA and protein sequence comparison.
* A building block for edit distance and shortest common supersequence.

## Usage
```python
from algorithms.dynamicprogramming.longestcommonsubsequence import lcs

assert lcs("AGGTAB", "GXTXAYB") == 4   # "GTAB"
assert lcs("abc", "def") == 0
```

## Common mistakes
* Confusing subsequence with substring (contiguous): different recurrence.
* Off-by-one between string indexes and table indexes (`table` has `len + 1` rows and columns).
* Building the table with `[[0] * m] * n`: every row is the same list object.

## How to run
Run the demo in `main()` at the end of `longest_common_subsequence.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.dynamicprogramming.longestcommonsubsequence.longest_common_subsequence
```
