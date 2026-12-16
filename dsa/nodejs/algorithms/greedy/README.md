# Greedy algorithms

Make the locally best choice at each step and never undo it; correct only when an exchange argument proves the local choice is safe.

No lesson is built yet in Node.js; every row below is coming.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Activity selection | `activityselection/` (coming) | sort by finish time, take every compatible activity | O(n log n) | O(n) |
| Fractional knapsack | `fractionalknapsack/` (coming) | take items by value/weight ratio, split the last one | O(n log n) | O(n) |
| Huffman coding | `huffmancoding/` (coming) | merge the two least frequent nodes with a min-heap | O(n log n) | O(n) |
| Job sequencing with deadlines | `jobsequencing/` (coming) | most profitable jobs first, latest free slot | O(n log n) with union-find | O(n) |

Adding one: create `<algorithm>/` with the code, `index.js` and `README.md`, then add
`export * from './<algorithm>/index.js';` to this folder's [`index.js`](index.js) and turn its row
above into a link. See "Adding a lesson" in [`../../README.md`](../../README.md).
