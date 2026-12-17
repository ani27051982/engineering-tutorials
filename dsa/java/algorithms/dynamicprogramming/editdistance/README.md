# Edit distance (`EditDistance`)

The Levenshtein distance between two strings: the fewest single-character **inserts**,
**deletes** and **substitutions** that turn `a` into `b`, each costing 1. Comparison is
case-sensitive and there are no transpositions (`"ab"` → `"ba"` costs 2).

## How it works
1. `d[i][j]` = distance between the first `i` characters of `a` and the first `j` of `b`.
2. Base cases: `d[0][j] = j` (insert everything) and `d[i][0] = i` (delete everything).
3. If `a[i-1] == b[j-1]`, the last characters line up for free: `d[i][j] = d[i-1][j-1]`.
4. Otherwise pay 1 for the cheapest last move:
   `1 + min(d[i-1][j]` (delete `a[i-1]`), `d[i][j-1]` (insert `b[j-1]`),
   `d[i-1][j-1]` (substitute)`)`.
5. Each row reads only the row above it, so the code keeps two rows of length `|b| + 1`.

| | "" | s | i | t |
|---|---|---|---|---|
| "" | 0 | 1 | 2 | 3 |
| k | 1 | 1 | 2 | 3 |
| i | 2 | 2 | 1 | 2 |
| t | 3 | 3 | 2 | 1 |

## Complexity
| Time | Space |
|---|---|
| O(\|a\| · \|b\|) | O(\|b\|) (two rows; the full table is O(\|a\| · \|b\|)) |

## When to use it
- Spell checking and "did you mean", fuzzy matching, DNA alignment (with weighted costs),
  diffing short strings.
- For long texts use a banded version (only cells near the diagonal) or a diff algorithm
  (Myers) that works on lines.
- Keep the full table if you also need the list of edits (walk back from `d[|a|][|b|]`).

## Usage
```java
import algorithms.dynamicprogramming.editdistance.EditDistance;

EditDistance.editDistance("kitten", "sitting"); // 3
EditDistance.editDistance("", "abc");           // 3
EditDistance.editDistance("A", "a");            // 1 (case-sensitive)
```
There are no error cases.

## Common mistakes
- Initialising the first row/column to 0 instead of `0..n` (wrong whenever one string is empty).
- Charging 2 for a substitution (that is delete + insert, the LCS-based distance).
- Comparing case-insensitively when the problem does not ask for it.

## How to run
`EditDistance` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.dynamicprogramming.editdistance.EditDistance
# or, without make:
mvn -q compile && java -cp target/classes algorithms.dynamicprogramming.editdistance.EditDistance
```

## Related lessons
- [longestcommonsubsequence](../longestcommonsubsequence/README.md): same table shape; with only
  inserts and deletes the distance is `|a| + |b| - 2 · lcs`.
