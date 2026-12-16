# Sliding window

Maintain a contiguous window over an array or string and update its summary incrementally as it slides, instead of recomputing it.

No lesson is built yet in Node.js; every row below is coming.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Max sum subarray of size k | `maxsumsubarray/` (coming) | add the entering element, subtract the leaving one | O(n) | O(1) |
| Longest substring without repeating characters | `longestsubstringwithoutrepeats/` (coming) | grow right, shrink left past the repeat | O(n) | O(alphabet) |
| Minimum window substring | `minimumwindowsubstring/` (coming) | expand until valid, shrink while still valid | O(n + m) | O(alphabet) |

Adding one: create `<algorithm>/` with the code, `index.js` and `README.md`, then add
`export * from './<algorithm>/index.js';` to this folder's [`index.js`](index.js) and turn its row
above into a link. See "Adding a lesson" in [`../../README.md`](../../README.md).
