# String matching

Find every occurrence of a pattern of length m in a text of length n. All four search
functions share one contract: every start index, ascending, overlapping matches included;
an empty pattern raises `ValueError`.

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [naive](naive/README.md) | ready | `naive_search(text, pattern)`: try the pattern at every position | O(n · m) | O(1) |
| [kmp](kmp/README.md) | ready | `kmp_search`, `prefix_function`: a failure table avoids re-reading the text | O(n + m) | O(m) |
| [rabinkarp](rabinkarp/README.md) | ready | `rabin_karp_search`, `rabin_karp_hash`: rolling hash, verify every hit | O(n + m) avg, O(n · m) worst | O(1) |
| [zalgorithm](zalgorithm/README.md) | ready | `z_search`, `z_array`: Z-array of pattern + text (no separator needed) | O(n + m) | O(n + m) |
| [manacher](manacher/README.md) | ready | `manacher(s)`: longest palindromic substring in linear time (not a pattern search) | O(n) | O(n) |

## Usage
```python
from algorithms.stringmatching.kmp import kmp_search
from algorithms.stringmatching.manacher import manacher

assert kmp_search("abababa", "aba") == [0, 2, 4]
assert manacher("babad") == "bab"
```
