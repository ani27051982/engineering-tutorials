# Knuth-Morris-Pratt (KMP) (Go)

Package `tutorials/dsa/algorithms/stringmatching/kmp`, file `kmp.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/stringmatching/kmp/demo
```

## What it is

String matching in linear time. When a mismatch happens after `k` matched
characters, the naive method moves one step and re-reads them; KMP already
knows how much of the pattern still matches and continues from there, so
the text is read exactly once. Search contract: see the
[naive lesson](../naive/README.md).

## How it works

**Prefix function.** `pi[i]` = length of the longest proper prefix of
`pattern[:i+1]` that is also its suffix (a *border*). For `"abab"`:
`[0, 0, 1, 2]`. Build it with the same fall-back loop used by the search,
matching the pattern against itself.

**Search.**

1. `k` = number of pattern characters matched so far.
2. For each text character: while `k > 0` and it does not match
   `pattern[k]`, set `k = pi[k-1]` (shorter border that still matches).
3. If it matches, `k++`.
4. If `k == m`: report `i - m + 1` and set `k = pi[m-1]` so an overlapping
   match can continue.

## Complexity

| | Time | Space |
|---|---|---|
| `PrefixFunction` | O(m) | O(m) |
| `KMPSearch` | O(n + m) | O(m) |

## When to use it

Streaming text (never looks back), worst-case guarantees, many searches for
the same pattern. The prefix function alone solves "shortest period of a
string" (`m - pi[m-1]`) and border problems.

## API

```go
func PrefixFunction(pattern string) []int
func KMPSearch(text, pattern string) ([]int, error) // ErrEmptyPattern
```

## Usage

```go
kmp.PrefixFunction("aabaaab")     // [0 1 0 1 2 2 3]
kmp.KMPSearch("abababab", "abab") // [0 2 4]
```

## Common mistakes

* **Resetting `k = 0` after a match**: misses overlapping matches.
* **The `pi[0] = -1` convention** (from some textbooks) leaking into the
  returned array.
* **Using `if` instead of `while`** for the fall-back.

## Related lessons

* [Z-algorithm](../zalgorithm/README.md): another linear-time border structure.
* [Naive](../naive/README.md), [Rabin-Karp](../rabinkarp/README.md)
