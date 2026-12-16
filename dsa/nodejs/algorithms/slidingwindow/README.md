# Sliding window

Maintain a contiguous window over an array or string and update its summary incrementally as
it slides, instead of recomputing it. Two flavours:
- **fixed size** (`k` elements): add the entering element, remove the leaving one;
- **variable size**: grow the right edge, and move the left edge forward whenever the window
  breaks (longest valid window) or while it stays valid (shortest valid window). The left edge
  never moves backwards, so the whole scan is O(n).

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Max sum subarray of size k | [maxsumsubarray](maxsumsubarray/README.md) | add the entering element, subtract the leaving one | O(n) | O(1) |
| Longest substring without repeating characters | [longestsubstringwithoutrepeats](longestsubstringwithoutrepeats/README.md) | grow right, jump left past the repeat; leftmost on ties | O(n) | O(alphabet) |
| Minimum window substring | [minimumwindowsubstring](minimumwindowsubstring/README.md) | expand until valid, shrink while still valid; with multiplicity | O(n + m) | O(alphabet) |

Adding one: create `<algorithm>/` with the code, `index.js` and `README.md`, then add
`export * from './<algorithm>/index.js';` to this folder's [`index.js`](index.js) and add its row
above. See "Adding a lesson" in [`../../README.md`](../../README.md).
