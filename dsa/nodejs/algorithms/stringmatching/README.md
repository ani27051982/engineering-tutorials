# String matching

Find every occurrence of a pattern in a text.

No lesson is built yet in Node.js; every row below is coming.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Naive matching | `naive/` (coming) | try every alignment | O(n m) | O(1) |
| Knuth-Morris-Pratt | `kmp/` (coming) | failure function avoids re-reading the text | O(n + m) | O(m) |
| Rabin-Karp | `rabinkarp/` (coming) | rolling hash, verify on hash match | O(n + m) avg | O(1) |
| Z-algorithm | `zalgorithm/` (coming) | Z-array of pattern + separator + text | O(n + m) | O(n + m) |
| Manacher | `manacher/` (coming) | longest palindromic substring in linear time | O(n) | O(n) |

Adding one: create `<algorithm>/` with the code, `index.js` and `README.md`, then add
`export * from './<algorithm>/index.js';` to this folder's [`index.js`](index.js) and turn its row
above into a link. See "Adding a lesson" in [`../../README.md`](../../README.md).
