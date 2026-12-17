# Longest substring without repeating characters (Go)

Package `tutorials/dsa/algorithms/slidingwindow/longestsubstringwithoutrepeats`, file `longest_substring.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/slidingwindow/longestsubstringwithoutrepeats/demo
```

## What it is

The longest run of consecutive characters with no character twice. For
`"abcabcbb"` it is `"abc"`. On ties the **leftmost** wins (`"pwwkew"` gives
`"wke"`, not `"kew"`). Characters are bytes, compared case-sensitively.

## How it works

1. Keep a window `[start, i]` with no repeats and `last[ch]`, the latest
   index of each byte (-1 = never seen).
2. For each `i`: if `last[s[i]] >= start`, the repeat is inside the window,
   so set `start = last[s[i]] + 1`. An older occurrence (before `start`) is
   ignored.
3. Record `last[s[i]] = i`; if the window is strictly longer than the best,
   remember it.

Each index enters the window once and `start` only moves forward, so the
whole scan is linear.

## Complexity

| | Time | Space |
|---|---|---|
| `LongestSubstringWithoutRepeats` | O(n) | O(1) (256 entries) |

## When to use it

The model for "longest window satisfying a condition that breaks when a
character repeats / exceeds a count" (at most k distinct, at most k
replacements). For Unicode text, key the map by rune instead of byte.

## API

```go
func LongestSubstringWithoutRepeats(s string) string // length = len(result)
```

## Usage

```go
longestsubstringwithoutrepeats.LongestSubstringWithoutRepeats("abcabcbb") // "abc"
```

## Common mistakes

* **Moving `start` backwards** when a character was seen before the window:
  `"abba"` must give `"ab"`, not `"bba"`.
* **Updating the best on `>=`**: returns a later window on ties.
* **Restarting the window from scratch** at each repeat: O(n^2).

## Related lessons

* [Minimum window substring](../minimumwindowsubstring/README.md),
  [Maximum sum subarray](../maxsumsubarray/README.md)
