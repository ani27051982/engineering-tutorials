# Naive string matching (Go)

Package `tutorials/dsa/algorithms/stringmatching/naive`, file `naive.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/stringmatching/naive/demo
```

## What it is

Find every position where a pattern occurs in a text by trying each start
position. It is the baseline the other string-matching lessons improve on.

All four search lessons share one contract: `XxxSearch(text, pattern)`
returns every 0-based start index in ascending order, **overlapping**
matches included; a pattern longer than the text gives `[]`; an empty
pattern is an error (`ErrEmptyPattern`).

## How it works

1. For `i = 0 .. n - m` (inclusive):
2. compare `text[i+j]` with `pattern[j]` for `j = 0, 1, ...` until a
   mismatch or `j == m`;
3. `j == m` means a match at `i`.

## Complexity

| | Time | Space |
|---|---|---|
| `NaiveSearch` | O(n * m) worst, close to O(n) on typical text | O(1) |

## When to use it

Short patterns and texts, or as the obviously correct oracle in tests. Go's
`strings.Index` uses a smarter mix (Rabin-Karp and more) in the library.

## API

```go
func NaiveSearch(text, pattern string) ([]int, error) // ErrEmptyPattern
```

## Usage

```go
naive.NaiveSearch("abababa", "aba") // [0 2 4]
```

## Common mistakes

* **Loop bound `i < n - m`**: misses a match that ends at the last character
  (pattern == whole text).
* **Skipping ahead by `m` after a match**: loses overlapping matches.

## Related lessons

* [KMP](../kmp/README.md), [Rabin-Karp](../rabinkarp/README.md), [Z-algorithm](../zalgorithm/README.md)
