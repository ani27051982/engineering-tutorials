# Z-algorithm (Go)

Package `tutorials/dsa/algorithms/stringmatching/zalgorithm`, file `z_algorithm.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/stringmatching/zalgorithm/demo
```

## What it is

The Z-array of a string `s`: `z[i]` = length of the longest common prefix of
`s` and `s[i:]`. Here `z[0] = len(s)` by that definition. For `"aabxaab"`:
`[7, 1, 0, 0, 3, 1, 0]`. Computed in linear time, it answers "where does a
prefix reappear?", which gives pattern search for free. Search contract: see
the [naive lesson](../naive/README.md).

## How it works

**Z-array.**

1. Keep `[left, right)`, the rightmost segment known to equal a prefix of `s`.
2. For `i` inside it, `s[i:right]` is a copy of `s[i-left:right-left]`, so
   start with `z[i] = min(right - i, z[i - left])`.
3. Extend by direct comparison beyond that; if `i + z[i] > right`, the
   segment becomes `[i, i + z[i])`.

**Search.** Take `z = ZArray(pattern + text)`; every `i` in
`[m, n]` with `z[i] >= m` is a match at `i - m`. No `$` separator is used,
because the text may contain any byte; `>= m` instead of `== m` makes that
safe.

## Complexity

| | Time | Space |
|---|---|---|
| `ZArray` | O(n) | O(n) |
| `ZSearch` | O(n + m) | O(n + m) |

## When to use it

Pattern search, counting distinct substrings, string periods, and anything
KMP's prefix function does: the two are interchangeable, and many find the
Z-array easier to reason about.

## API

```go
func ZArray(s string) []int
func ZSearch(text, pattern string) ([]int, error) // ErrEmptyPattern
```

## Usage

```go
zalgorithm.ZArray("aaaaa")                // [5 4 3 2 1]
zalgorithm.ZSearch("abracadabra", "abra") // [0 7]
```

## Common mistakes

* **`z[0] = 0` convention** when the contract says `len(s)`.
* **A separator that can occur in the text** (`"$"`): false or missed matches.
* **Not reusing the window** (always comparing from scratch): O(n^2).

## Related lessons

* [KMP](../kmp/README.md), [Naive](../naive/README.md), [Manacher](../manacher/README.md)
