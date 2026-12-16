# Greedy algorithms (Go)

Make the locally best choice at each step and never undo it. Correct only
when an exchange argument proves the local choice is safe: some optimal
solution starts with the greedy choice, so committing to it loses nothing.
Each algorithm is its own package with code, unit tests, a runnable
`example_test.go` and a README.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Activity selection | [`activityselection/`](activityselection/README.md) | most non-overlapping activities, earliest finish first; original indices | O(n log n) | O(n) |
| Fractional knapsack | [`fractionalknapsack/`](fractionalknapsack/README.md) | best value when items may be split, by value/weight ratio | O(n log n) | O(n) |
| Huffman coding | [`huffmancoding/`](huffmancoding/README.md) | optimal prefix-free codes, canonical (frequency, creation) tie-break | O(n log n) | O(n) |
| Job sequencing with deadlines | [`jobsequencing/`](jobsequencing/README.md) | max profit of unit jobs, each in the latest free slot | O(n log n + n * D) | O(n + D) |

Greedy fails for many look-alike problems: the 0/1 knapsack (use
[DP](../dynamicprogramming/knapsack/README.md)) and coin change with
arbitrary coins ([DP](../dynamicprogramming/coinchange/README.md)).
