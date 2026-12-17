# Z-algorithm (R)

File: [`z_algorithm.R`](z_algorithm.R) · functions `z_array(s)`, `z_search(text, pattern)`

## What it is
The Z-array of a string: `z[i]` = length of the longest common prefix of `s`
and `s[i..]`. By this definition `z[0] = nchar(s)`. Searching is a by-product:
compute the Z-array of `pattern + text`.

## How it works
1. Keep the window `[left, right)` that reaches furthest right and matches a
   prefix of `s`.
2. For `i` inside it, `s[i..]` mirrors `s[i − left..]`, so `z[i]` starts at
   `min(right − i, z[i − left])` for free.
3. Extend by direct comparison beyond `right`; if it now reaches further,
   move the window.
**Search:** Z-values of `pattern + text` with **no separator**; text position
`j` is a match when the value at `m + j` is `>= m`. (A `"$"` separator would
break if the text contains `"$"`.)

## Complexity
| | Time | Space |
|---|---|---|
| `z_array` | O(n) | O(n) |
| `z_search` | O(n + m) | O(n + m) |

## When to use it
Pattern search, finding all periods of a string, counting distinct
substrings, string compression checks; a simpler alternative to KMP to explain.

## When not to
Streaming text where you cannot hold `pattern + text` in memory: KMP works
one character at a time.

## API
* `z_array(s)`: numeric vector of length `nchar(s)` (`numeric(0)` for `""`).
* `z_search(text, pattern)`: every 0-based start position where `pattern` occurs,
ascending, **overlapping matches included**, as a numeric vector
(`numeric(0)` when there is none or the pattern is longer than the text).
`tutorial_value_error` for an empty pattern or non-string arguments.
All four search lessons share this contract and the same fixture cases.

## Usage
```r
source("load_all.R")
z_array("aabxaab")        # 7 1 0 0 3 1 0
z_search("banana", "a")   # 1 3 5
```

## Common mistakes
* The `z[0] = 0` convention from some books (this contract uses the length).
* A separator character that can occur in the text.
* Comparing past the end of the string while extending.

## How to run
[`z_algorithm.R`](z_algorithm.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/stringmatching/zalgorithm/z_algorithm.R
```

## Related lessons
* [kmp](../kmp/README.md): the prefix function carries the same information.
* [manacher](../manacher/README.md): the same "reuse the furthest window" trick for palindromes.
