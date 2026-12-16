# Greedy algorithms (Rust)

Make the locally best choice at each step and never undo it; correct only when the problem has the greedy-choice property.

Every algorithm gets its own folder here (`<algorithm>/mod.rs` + `README.md`) and is
declared with `pub mod <algorithm>;` in [`mod.rs`](mod.rs).

| Folder | Algorithm | What it does | Time | Status |
|---|---|---|---|---|
| `activityselection/` | Activity selection | pick the most non-overlapping intervals by earliest finish time | O(n log n) | coming |
| `fractionalknapsack/` | Fractional knapsack | take items by value/weight ratio, splitting the last one | O(n log n) | coming |
| `huffmancoding/` | Huffman coding | optimal prefix-free code by repeatedly merging the two rarest symbols | O(n log n) | coming |
| `jobsequencing/` | Job sequencing with deadlines | schedule the most profitable jobs that meet their deadlines | O(n log n) to O(n²) | coming |
