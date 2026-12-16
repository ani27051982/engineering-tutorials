# String matching

Find every occurrence of a pattern in a text, or structure inside a string, faster than comparing at every position. Nothing is built yet in Java; each algorithm will get its own folder
(`algorithms.stringmatching.<folder>.<Class>`) with code, a README and tests.

| Folder | Summary | Time | Space | Status |
|---|---|---|---|---|
| naive | compare the pattern at every position | O(n · m) | O(1) | coming |
| kmp | Knuth-Morris-Pratt with a failure function | O(n + m) | O(m) | coming |
| rabinkarp | rolling hash, verify on hash match | O(n + m) avg | O(1) | coming |
| zalgorithm | Z-array of longest prefix matches | O(n + m) | O(n + m) | coming |
| manacher | longest palindromic substring | O(n) | O(n) | coming |
