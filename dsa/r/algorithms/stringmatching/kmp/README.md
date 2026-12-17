# Knuth-Morris-Pratt (KMP) (R)

File: [`kmp_search.R`](kmp_search.R) · functions `prefix_function(pattern)`, `kmp_search(text, pattern)`

## What it is
String search in O(n + m) that never moves backwards in the text. After a
mismatch, the **prefix function** says how much of the pattern is still
matched, so no character of the text is compared twice in vain.

## How it works
**Prefix function.** `pi[i]` = length of the longest *proper* prefix of
`pattern[0..i]` that is also its suffix (`pi[0] = 0`). Built left to right
with `k` = current border: while the next character does not extend it,
fall back `k = pi[k - 1]`; if it matches, `k += 1`.

**Search.** Scan the text with `k` = characters matched:
1. while `k > 0` and `text[i] != pattern[k]`, fall back `k = pi[k - 1]`;
2. if they match, `k += 1`;
3. when `k == m`, report `i - m + 1` and fall back `k = pi[m - 1]` (not 0),
   so overlapping matches are found.

## Complexity
| | Time | Space |
|---|---|---|
| `prefix_function` | O(m) | O(m) |
| `kmp_search` | O(n + m) | O(m) |

## When to use it
Guaranteed linear search on adversarial or repetitive input, streaming text
(it never looks back), finding periods and borders of a string (`m - pi[m-1]`
is the shortest period).

## When not to
For one-off searches in ordinary text, the naive search or built-ins are
fine; for many patterns at once, use Aho-Corasick (KMP generalised to a trie).

## API
* `prefix_function(pattern)`: numeric vector of length `nchar(pattern)`
  (`numeric(0)` for `""`).
* `kmp_search(text, pattern)`: every 0-based start position where `pattern` occurs,
ascending, **overlapping matches included**, as a numeric vector
(`numeric(0)` when there is none or the pattern is longer than the text).
`tutorial_value_error` for an empty pattern or non-string arguments.
All four search lessons share this contract and the same fixture cases.

## Usage
```r
source("load_all.R")
prefix_function("ababaca")              # 0 0 1 2 3 0 1
kmp_search("aabaabaaab", "aabaa")       # 0 3 (overlapping)
```

## Common mistakes
* Resetting `k` to 0 after a match: overlapping occurrences are missed.
* The `pi[0] = -1` convention from some books leaking into the output.
* Off-by-one between 0-based `pi` indices and R's 1-based vectors
  (`pi[k - 1]` in the formula is `pi[k]` in R).

## How to run
[`kmp_search.R`](kmp_search.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/stringmatching/kmp/kmp_search.R
```

## Related lessons
* [zalgorithm](../zalgorithm/README.md): another linear prefix-matching table.
* [naive](../naive/README.md): the baseline.
