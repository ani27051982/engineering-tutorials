# Manacher's algorithm (R)

File: [`manacher.R`](manacher.R) · function `manacher(s)`

## What it is
The longest palindromic substring in linear time; the **leftmost** one on
ties. `"babad"` → `"bab"`, `"cbbd"` → `"bb"`.

## How it works
1. Interleave a separator: `"aba"` → `# a # b # a #`. Every palindrome, odd or
   even, now has one centre. (In R the separator is the code 0, which no
   real character has.)
2. `p[i]` = radius of the palindrome centred at position `i`. Keep the
   palindrome that reaches furthest right, `(center, right)`; inside it, the
   mirror position `2·center − i` gives `p[i] >= min(right − i, p[mirror])`
   for free; then expand by comparison.
3. The radius is the palindrome's length in `s`, starting (0-based) at
   `(i − p[i]) %/% 2`. Pick the largest radius; on equal length the smallest start.

## Complexity
| | Time | Space |
|---|---|---|
| `manacher` | O(n) | O(n) |
| expand around every centre | O(n²) | O(1) |

## When to use it
Longest palindrome queries, counting palindromic substrings (sum of
`(p[i] + 1) %/% 2`), palindrome-related DNA analysis.

## When not to
For short strings the O(n²) "expand around centre" is simpler and fast
enough. For palindromic *subsequences* (not contiguous), use DP.

## API
`manacher(s)`: the palindrome (`""` for `""`). `tutorial_value_error` if `s`
is not a single string. Case-sensitive.

## Usage
```r
source("load_all.R")
manacher("forgeeksskeegfor")   # "geeksskeeg"
manacher("babad")              # "bab" (leftmost; "aba" is as long)
```

## Common mistakes
* Only odd-length centres: `"cbbd"` would give `"c"`.
* Taking the rightmost on ties.
* Off-by-one between the transformed and the original positions.

## How to run
[`manacher.R`](manacher.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/stringmatching/manacher/manacher.R
```

## Related lessons
* [zalgorithm](../zalgorithm/README.md): the same furthest-window reuse.
* [validpalindrome](../../twopointers/validpalindrome/README.md): checking one string.
