# Minimum window substring (R)

File: [`minimum_window_substring.R`](minimum_window_substring.R) · function `minimum_window_substring(s, t)`

## What it is
The shortest substring of `s` that contains every character of `t`, **with
multiplicity** (`t = "aa"` needs two `a`). Leftmost among the shortest; `""`
if there is none or `t` is empty. Case-sensitive.

## How it works
1. `need[ch]` = how many more `ch` the window needs (negative = surplus);
   `missing` = characters of `t` still missing.
2. Move `right` across `s`: if `need[ch] > 0` it was really needed, so
   `missing` drops; then `need[ch]` drops.
3. While `missing == 0` (window valid): record it if strictly shorter than the
   best, then remove `s[left]`; if its `need` becomes positive the window is
   missing it again. Advance `left`.
Each character enters and leaves the window once.

## Complexity
| | Time | Space |
|---|---|---|
| `minimum_window_substring` | O(\|s\| + \|t\|) | O(alphabet) |

## When to use it
Smallest snippet of a document that covers all search terms, shortest time
span in a log containing all required events.

## When not to
When order matters (the characters of `t` must appear in sequence), this is
a different problem (minimum window subsequence, DP).

## API
`minimum_window_substring(s, t)`: the window or `""`.
`tutorial_value_error` unless both are single strings.

## Usage
```r
source("load_all.R")
minimum_window_substring("ADOBECODEBANC", "ABC")  # "BANC"
minimum_window_substring("a", "aa")               # ""
```

## Common mistakes
* Ignoring multiplicity (a set instead of counts).
* Folding case: `("aAbB", "ab")` must give `"aAb"`.
* Recording on `<=`: the leftmost answer is lost.

## How to run
[`minimum_window_substring.R`](minimum_window_substring.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/slidingwindow/minimumwindowsubstring/minimum_window_substring.R
```

## Related lessons
* [longestsubstringwithoutrepeats](../longestsubstringwithoutrepeats/README.md).
* [naive](../../stringmatching/naive/README.md): exact substring search.
