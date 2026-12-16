# Greedy algorithms

Make the locally best choice at each step and never undo it. That is correct only when an
**exchange argument** proves the local choice is safe: some optimal solution starts with it.
When no such argument exists (0/1 knapsack, coin change with arbitrary coins) greedy can be
arbitrarily wrong and dynamic programming is needed.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Activity selection | [activityselection](activityselection/README.md) | sort by finish time, take every compatible activity; original indices | O(n log n) | O(n) |
| Fractional knapsack | [fractionalknapsack](fractionalknapsack/README.md) | take items by value/weight ratio, split the last one | O(n log n) | O(n) |
| Huffman coding | [huffmancoding](huffmancoding/README.md) | merge the two least frequent nodes; heap keyed by (freq, creation number) | O(n log n) | O(n) |
| Job sequencing with deadlines | [jobsequencing](jobsequencing/README.md) | most profitable job first, latest free slot | O(n log n + n·D) | O(n + D) |

Adding one: create `<algorithm>/` with the code, `index.js` and `README.md`, then add
`export * from './<algorithm>/index.js';` to this folder's [`index.js`](index.js) and add its row
above. See "Adding a lesson" in [`../../README.md`](../../README.md).
