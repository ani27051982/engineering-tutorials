# String matching (Go)

Find occurrences of a pattern in a text faster than checking every position
from scratch. The four search lessons share one contract:
`XxxSearch(text, pattern) ([]int, error)` returns every 0-based start index
in ascending order, **overlapping** matches included; a pattern longer than
the text gives `[]`; an empty pattern returns `ErrEmptyPattern`. Strings
are compared byte by byte. Each algorithm is its own package with code,
unit tests, a runnable `example_test.go` and a README.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Naive matching | [`naive/`](naive/README.md) | try every start position | O(n * m) | O(1) |
| Knuth-Morris-Pratt | [`kmp/`](kmp/README.md) | prefix function; never re-reads the text | O(n + m) | O(m) |
| Rabin-Karp (rolling hash) | [`rabinkarp/`](rabinkarp/README.md) | compare window hashes, verify hits | O(n + m) expected, O(n * m) worst | O(1) |
| Z-algorithm | [`zalgorithm/`](zalgorithm/README.md) | Z-array of pattern + text, no separator | O(n + m) | O(n + m) |
| Manacher (longest palindromic substring) | [`manacher/`](manacher/README.md) | leftmost longest palindrome via mirrored radii | O(n) | O(n) |
