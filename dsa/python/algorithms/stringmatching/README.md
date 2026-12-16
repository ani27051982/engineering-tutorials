# String matching

Find every occurrence of a pattern of length m in a text of length n.

No algorithm in this category is built yet. Each one will get its own folder
`algorithms/stringmatching/<algorithm>/` with code and a README.

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| naive | coming | try the pattern at every position | O(n · m) | O(1) |
| kmp | coming | Knuth-Morris-Pratt: a failure table avoids re-reading the text | O(n + m) | O(m) |
| rabinkarp | coming | rolling hash of each window, verify on a hash match | O(n + m) avg, O(n · m) worst | O(1) |
| zalgorithm | coming | Z-array of pattern + separator + text | O(n + m) | O(n + m) |
| manacher | coming | longest palindromic substring in linear time (not a pattern search) | O(n) | O(n) |
