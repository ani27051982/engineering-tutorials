# Valid palindrome (R)

File: [`is_palindrome.R`](is_palindrome.R) · function `is_palindrome(text)`

## What it is
Whether a string reads the same forwards and backwards when only ASCII
letters and digits count and case is ignored.
"A man, a plan, a canal: Panama" is a palindrome.

## How it works
1. Lower-case the text and split it into characters.
2. `i` starts at the left, `j` at the right.
3. Skip any character that is not `a-z` or `0-9` on either side.
4. If the two characters differ, return `FALSE`; otherwise move both inwards.
5. When the pointers meet, return `TRUE` (so `""` is a palindrome).

## Complexity
O(n) time; O(n) space in R for the split characters (O(1) in languages that
index into the string directly).

## When to use it
Palindrome checks, comparing a sequence with its reverse without building
the reverse, the "two ends moving in" pattern in general.

## API
`is_palindrome(text)`: `TRUE` or `FALSE` for a single string;
anything else → `tutorial_value_error`.

## Usage
```r
source("load_all.R")
is_palindrome("No 'x' in Nixon")   # TRUE
is_palindrome("race a car")        # FALSE
```

## Common mistakes
* Locale-dependent classes: R's `[[:alnum:]]` also matches accented letters,
  so the lesson uses an explicit ASCII class and all languages agree.
* Building a cleaned, reversed copy: correct, but it misses the point and
  uses more memory.
* Forgetting that an empty or punctuation-only string counts as a palindrome.

## How to run
[`is_palindrome.R`](is_palindrome.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/twopointers/validpalindrome/is_palindrome.R
```
