# Edit distance (Levenshtein) (Go)

Package `tutorials/dsa/algorithms/dynamicprogramming/editdistance`, file `edit_distance.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/dynamicprogramming/editdistance/demo
```

## What it is

The minimum number of single-character edits (insert, delete, substitute,
each costing 1) that turn one string into another. `kitten -> sitting` is 3:
`k->s`, `e->i`, insert `g`. Comparison is byte by byte and case-sensitive.

## How it works

1. `dp[i][j]` = distance between the first `i` characters of `a` and the
   first `j` of `b`.
2. Base cases: `dp[i][0] = i` (delete everything), `dp[0][j] = j` (insert
   everything).
3. Otherwise take the cheapest of: delete `a[i-1]` (`dp[i-1][j] + 1`),
   insert `b[j-1]` (`dp[i][j-1] + 1`), or match/substitute
   (`dp[i-1][j-1] + 0 or 1`).
4. Row `i` only reads row `i-1`, so the code keeps two rows and swaps them.

## Complexity

| | Time | Space |
|---|---|---|
| `EditDistance` | O(len(a) * len(b)) | O(len(b)) |

## When to use it

Spell checking and "did you mean", fuzzy matching, DNA alignment (with other
costs), diff tools. Not when transpositions should cost 1 (use
Damerau-Levenshtein) or when only substitutions are allowed (Hamming).

## API

```go
func EditDistance(a, b string) int
```

## Usage

```go
editdistance.EditDistance("kitten", "sitting") // 3
editdistance.EditDistance("A", "a")            // 1
```

## Common mistakes

* **Not initialising the first row/column** to `0..n`: one empty string
  then gives 0 instead of the other string's length.
* **Charging 2 for a substitution** (delete + insert): `"a"` vs `"b"` is 1.
* **Folding case**: `"A"` vs `"a"` is 1 here.

## Related lessons

* [Longest common subsequence](../longestcommonsubsequence/README.md): the
  same table shape with a different recurrence.
