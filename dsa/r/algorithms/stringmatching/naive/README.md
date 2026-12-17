# Naive string search (R)

File: [`naive_search.R`](naive_search.R) · function `naive_search(text, pattern)`

## What it is
Find every occurrence of a pattern in a text by trying the pattern at every
possible starting position. The baseline every other matcher is measured
against.

## How it works
1. For each start `i = 0 .. n - m` (including `n - m` itself):
2. compare `pattern` with `text[i .. i + m - 1]` character by character,
   stopping at the first mismatch;
3. if all `m` characters matched, record `i`.

## Complexity
| | Time | Space |
|---|---|---|
| `naive_search` | O(n·m) worst case (`"aaa…a"` / `"aa…ab"`), O(n) typical | O(1) |

## When to use it
Short patterns and texts, one-off searches, and as a test oracle for the
clever algorithms (see the integration test).

## When not to
Long, repetitive texts or many searches: use [KMP](../kmp/README.md) or
[Z](../zalgorithm/README.md) for a guaranteed O(n + m), or Rabin-Karp for many
patterns. In R itself, `gregexpr(pattern, text, fixed = TRUE)` finds
non-overlapping matches in C.

## API
`naive_search(text, pattern)`: every 0-based start position where `pattern` occurs,
ascending, **overlapping matches included**, as a numeric vector
(`numeric(0)` when there is none or the pattern is longer than the text).
`tutorial_value_error` for an empty pattern or non-string arguments.
All four search lessons share this contract and the same fixture cases.

## Usage
```r
source("load_all.R")
naive_search("abracadabra", "abra")  # 0 7
naive_search("aaaaa", "aa")          # 0 1 2 3
```

## Common mistakes
* Loop bound `i < n - m`: misses a match that ends at the last character
  (pattern equal to the whole text).
* Returning 1-based R positions; the shared contract is 0-based.

## How to run
[`naive_search.R`](naive_search.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/stringmatching/naive/naive_search.R
```

## Related lessons
* [kmp](../kmp/README.md), [rabinkarp](../rabinkarp/README.md), [zalgorithm](../zalgorithm/README.md): faster matchers with the same contract.
