# Edit distance (Levenshtein) (R)

File: [`edit_distance.R`](edit_distance.R) · function `edit_distance(a, b)`

## What it is
The fewest single-character edits (insert, delete, substitute; each costs 1)
that turn string `a` into string `b`. `"kitten"` → `"sitting"` costs 3.
Comparison is case-sensitive; transpositions are not a single edit here.

## How it works
1. `d[i, j]` = distance between the first `i` characters of `a` and the
   first `j` of `b`.
2. Base cases: `d[0, j] = j` (insert `j` characters) and `d[i, 0] = i`
   (delete `i` characters).
3. Otherwise `d[i, j] = min(d[i-1, j] + 1` (delete),
   `d[i, j-1] + 1` (insert), `d[i-1, j-1] + (a_i != b_j))` (substitute or keep).
4. Row `i` reads only row `i - 1`, so the code keeps two vectors (`prev`,
   `cur`) instead of the whole table.

## Complexity
| | Time | Space |
|---|---|---|
| `edit_distance` | O(\|a\| · \|b\|) | O(\|b\|) (two rows) |

## When to use it
Spell checking and "did you mean", fuzzy matching of names, DNA/protein
alignment (with other costs), diff tools, measuring how different two short
texts are.

## When not to
For long documents the O(n·m) table is too slow: use a line-based diff
(Myers) or bounded variants. If swapping adjacent letters should cost 1,
you want Damerau-Levenshtein instead.

## API
`edit_distance(a, b)`: the distance as a double. Both arguments must be
single strings (`tutorial_value_error` otherwise).

## Usage
```r
source("load_all.R")
edit_distance("kitten", "sitting")  # 3
edit_distance("", "abc")            # 3
edit_distance("A", "a")             # 1 (case-sensitive)
```

## Common mistakes
* Not initialising row 0 / column 0 to `0..n`: distances against an empty
  string come out 0.
* Pricing a substitution at 2 (delete + insert): `"a"` vs `"b"` must be 1.
* Comparing case-insensitively.
* Off-by-one between the table index and the string position (R vectors
  start at 1, so column `j` lives at `j + 1`).

## How to run
[`edit_distance.R`](edit_distance.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/dynamicprogramming/editdistance/edit_distance.R
```

## Related lessons
* [longestcommonsubsequence](../longestcommonsubsequence/README.md): the same
  table shape; with only inserts and deletes, distance = |a| + |b| − 2·LCS.
* [matrixchainmultiplication](../matrixchainmultiplication/README.md), another 2-D DP.
