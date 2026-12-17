# Manacher (longest palindromic substring) (Go)

Package `tutorials/dsa/algorithms/stringmatching/manacher`, file `manacher.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/stringmatching/manacher/demo
```

## What it is

The longest substring that reads the same backwards, in linear time. Ties
go to the **leftmost** (`"babad"` gives `"bab"`). Byte-wise, case-sensitive.

## How it works

1. Interleave `#`: `"abba"` becomes `"#a#b#b#a#"`. Every palindrome of `s`,
   odd or even, now has a centre character in `t`.
2. `p[i]` = radius of the longest palindrome in `t` centred at `i`; it
   equals the palindrome's length in `s`, which starts at `(i - p[i]) / 2`.
3. Track the palindrome reaching furthest right, `[center - p[center], right]`.
   For `i < right`, its mirror `2*center - i` already knows a lower bound:
   `p[i] = min(right - i, p[mirror])`.
4. Expand by comparing characters past that bound; move `center`/`right`
   if the new palindrome reaches further.
5. Pick the largest radius, and on equal radius the smallest start.

## Complexity

| | Time | Space |
|---|---|---|
| expand around every centre | O(n^2) | O(1) |
| `Manacher` | O(n) | O(n) |

## When to use it

Longest palindromic substring, counting all palindromic substrings (sum of
`(p[i] + 1) / 2`), palindrome queries on long strings. For short strings the
O(n^2) "expand around centre" is simpler.

## API

```go
func Manacher(s string) string
```

## Usage

```go
manacher.Manacher("cbbd") // "bb"
```

## Common mistakes

* **Only odd-length centres**: `"cbbd"` would give `"c"`.
* **Rightmost on ties**: `"babad"` must give `"bab"`, not `"aba"`.
* **Off-by-one converting back** from `t` positions to `s` positions.

## Related lessons

* [Z-algorithm](../zalgorithm/README.md): the same "reuse the rightmost window" idea.
* [Valid palindrome](../../twopointers/validpalindrome/README.md)
