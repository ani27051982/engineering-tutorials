# Edit distance (Levenshtein distance)

## What it is
The minimum number of single-character **insertions, deletions and substitutions**
that turn string `a` into string `b`. `"kitten"` → `"sitting"` takes 3:
substitute k→s, substitute e→i, insert g.

```python
edit_distance(a: str, b: str) -> int
```

Case-sensitive (`"A"` vs `"a"` is 1). No transpositions (that would be Damerau–Levenshtein). No errors.

## How it works
1. `dist[i][j]` = edit distance between the prefixes `a[:i]` and `b[:j]`.
2. Borders: `dist[0][j] = j` (insert `j` characters), `dist[i][0] = i` (delete `i`).
3. Otherwise look at the last characters:
   * delete `a[i-1]`: `dist[i-1][j] + 1`
   * insert `b[j-1]`: `dist[i][j-1] + 1`
   * substitute or keep: `dist[i-1][j-1] + (0 if a[i-1] == b[j-1] else 1)`
   and take the minimum.
4. The answer is `dist[len(a)][len(b)]`.

Each row only reads the row above, so the code keeps just two rows.

```
        ""  s  i  t  t  i  n  g
    ""   0  1  2  3  4  5  6  7
    k    1  1  2  3  4  5  6  7
    i    2  2  1  2  3  4  5  6
    t    3  3  2  1  2  3  4  5
    t    4  4  3  2  1  2  3  4
    e    5  5  4  3  2  2  3  4
    n    6  6  5  4  3  3  2  3
```

## Complexity
| | Time | Space |
|---|---|---|
| full table | O(n · m) | O(n · m) |
| two rows (this code) | O(n · m) | O(m) |

## When to use it
* Spell checkers and "did you mean?" suggestions.
* Fuzzy matching of names, DNA reads, OCR output.
* Diffing short strings. For long texts use a line-based diff (LCS) instead.
* If adjacent swaps are common typos, use Damerau–Levenshtein.

## Usage
```python
from algorithms.dynamicprogramming.editdistance import edit_distance

assert edit_distance("kitten", "sitting") == 3
assert edit_distance("", "abc") == 3
assert edit_distance("A", "a") == 1
```

## Common mistakes
* Initialising the first row/column to 0 instead of `0..n`: wrong whenever one string is empty.
* Charging 2 for a substitution (delete + insert): that is the LCS-based "indel" distance.
* Comparing case-insensitively when the contract is exact.

## How to run
Run the demo in `main()` at the end of `edit_distance.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.dynamicprogramming.editdistance.edit_distance
```

## Related lessons
[Longest common subsequence](../longestcommonsubsequence/README.md) (same table shape),
[knapsack](../knapsack/README.md) (the same trick taken further: one row).
