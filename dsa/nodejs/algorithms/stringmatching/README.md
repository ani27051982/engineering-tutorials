# String matching

Find every occurrence of a pattern in a text. The four search lessons share one contract:
`<name>Search(text, pattern)` returns every start index (0-based, ascending), **overlapping
matches included**; a pattern longer than the text gives `[]`; an empty pattern throws
`RangeError`. Manacher answers a related question: the longest palindrome inside a string.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Naive matching | [naive](naive/README.md) | try every alignment | O(n m) | O(1) |
| Knuth-Morris-Pratt | [kmp](kmp/README.md) | prefix (failure) function avoids re-reading the text | O(n + m) | O(m) |
| Rabin-Karp | [rabinkarp](rabinkarp/README.md) | rolling hash mod 1e9+7, verify every hash hit | O(n + m) expected | O(1) |
| Z-algorithm | [zalgorithm](zalgorithm/README.md) | Z-array of pattern + text (no separator), match where z >= m | O(n + m) | O(n + m) |
| Manacher | [manacher](manacher/README.md) | longest palindromic substring in linear time; leftmost on ties | O(n) | O(n) |

Adding one: create `<algorithm>/` with the code, `index.js` and `README.md`, then add
`export * from './<algorithm>/index.js';` to this folder's [`index.js`](index.js) and add its row
above. See "Adding a lesson" in [`../../README.md`](../../README.md).
