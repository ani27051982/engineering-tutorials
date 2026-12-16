# Minimum window substring (Go)

Package `tutorials/dsa/algorithms/slidingwindow/minimumwindowsubstring`, file `minimum_window.go`.

## What it is

The shortest substring of `s` that contains every character of `t`, counting
repeats (`t = "aa"` needs two `a`s). Leftmost among the shortest; `""` when
there is none or `t` is empty. Case-sensitive.

## How it works

1. `need[ch]` = copies of `ch` still required; `missing` = their total
   (starts at `len(t)`).
2. Move `right` forward; if `need[s[right]] > 0` that copy was useful, so
   `missing--`. Always `need[s[right]]--` (it may go negative: surplus).
3. While `missing == 0` the window is valid: record it if strictly shorter,
   then drop `s[left]` (`need[s[left]]++`; if that makes it positive, a
   required copy left, so `missing++`) and `left++`.

## Complexity

| | Time | Space |
|---|---|---|
| `MinimumWindowSubstring` | O(len(s) + len(t)) | O(1) (256 entries) |

## When to use it

"Smallest range covering all required items": log windows containing every
event type, shortest snippet containing all search terms (with words
instead of bytes).

## API

```go
func MinimumWindowSubstring(s, t string) string
```

## Usage

```go
minimumwindowsubstring.MinimumWindowSubstring("ADOBECODEBANC", "ABC") // "BANC"
```

## Common mistakes

* **Ignoring multiplicity** (a set instead of counts): `("a", "aa")` must be `""`.
* **Folding case**: `("aAbB", "ab")` is `"aAb"`.
* **Recording on `<=`**: returns a later window on ties.
* **Checking validity by comparing whole count tables** each step: O(256 n).

## Related lessons

* [Longest substring without repeats](../longestsubstringwithoutrepeats/README.md)
