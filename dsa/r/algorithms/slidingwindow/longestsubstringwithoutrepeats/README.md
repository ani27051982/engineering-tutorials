# Longest substring without repeating characters (R)

File: [`longest_substring_without_repeats.R`](longest_substring_without_repeats.R) · function `longest_substring_without_repeats(s)`

## What it is
The longest substring whose characters are all different; the **leftmost**
one when several are equally long. `"abcabcbb"` → `"abc"`, `"pwwkew"` → `"wke"`.
Its length is `nchar()` of the result.

## How it works
1. The window `start..i` never holds a repeat. `last[ch]` remembers where
   `ch` was last seen.
2. For each new character `ch` at `i`: if it was last seen *inside* the
   window (`last[ch] >= start`), move `start` to `last[ch] + 1`. A sighting
   before `start` is ignored, so `start` never moves backwards.
3. Update `last[ch] = i`; if the window is **strictly** longer than the best,
   remember it (keeps the leftmost on ties).

## Complexity
| | Time | Space |
|---|---|---|
| `longest_substring_without_repeats` | O(n) | O(alphabet) |

## When to use it
Longest run of unique items in a log or stream, the template for "longest
window that satisfies a condition".

## When not to
For Unicode text with a huge alphabet, use a hash map (an R environment)
instead of a vector indexed by code.

## API
`longest_substring_without_repeats(s)`: the substring (`""` for `""`).
`tutorial_value_error` if `s` is not a single string. Case-sensitive.

## Usage
```r
source("load_all.R")
longest_substring_without_repeats("abcabcbb")  # "abc"
longest_substring_without_repeats("abba")      # "ab"
nchar(longest_substring_without_repeats("pwwkew"))  # 3
```

## Common mistakes
* Jumping `start` to `last[ch] + 1` even when that is behind `start`
  (`"abba"` would give 3).
* Updating on `>=`: a later window of the same length replaces the leftmost.

## How to run
[`longest_substring_without_repeats.R`](longest_substring_without_repeats.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/slidingwindow/longestsubstringwithoutrepeats/longest_substring_without_repeats.R
```

## Related lessons
* [minimumwindowsubstring](../minimumwindowsubstring/README.md): shrink-while-valid windows.
* [maxsumsubarray](../maxsumsubarray/README.md): fixed-size windows.
