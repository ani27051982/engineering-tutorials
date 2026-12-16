# Greedy algorithms (Rust)

Make the locally best choice at each step and never undo it. That is only correct when the problem
has the **greedy-choice property** (some optimal answer starts with the greedy choice) and
**optimal substructure** (what is left is a smaller instance of the same problem); each lesson's
README gives the exchange argument that proves it. When the property fails (0/1 knapsack, coin
change with arbitrary coins), use dynamic programming instead.

Every algorithm has its own folder (`<algorithm>/mod.rs` + `README.md`), declared with
`pub mod <algorithm>;` in [`mod.rs`](mod.rs).

| Folder | Functions | What it does | Time | Status |
|---|---|---|---|---|
| [`activityselection/`](activityselection/README.md) | `activity_selection` | most non-overlapping intervals, by earliest finish time | O(n log n) | built |
| [`fractionalknapsack/`](fractionalknapsack/README.md) | `fractional_knapsack` | best value when items can be split, by value/weight ratio | O(n log n) | built |
| [`huffmancoding/`](huffmancoding/README.md) | `huffman_codes`, `huffman_total_bits` | optimal prefix-free code by merging the two rarest subtrees | O(n log n) | built |
| [`jobsequencing/`](jobsequencing/README.md) | `job_sequencing` | most profitable unit-time jobs that meet their deadlines (latest free slot) | O(n log n) + O(n² log n) worst-case slot search | built |
