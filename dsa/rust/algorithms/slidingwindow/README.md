# Sliding window (Rust)

Keep a contiguous window over a sequence and slide its ends forward, updating the answer
incrementally instead of recomputing it. Both ends only move forward, so every element enters and
leaves the window once: O(n) instead of O(n²) or O(n·k). **Fixed-size** windows move both ends
together; **variable-size** windows grow on the right and shrink on the left while (or until) a
condition holds.

Every algorithm has its own folder (`<algorithm>/mod.rs` + `README.md`), declared with
`pub mod <algorithm>;` in [`mod.rs`](mod.rs).

| Folder | Function | What it does | Time | Status |
|---|---|---|---|---|
| [`maxsumsubarray/`](maxsumsubarray/README.md) | `max_sum_subarray` | best sum of k consecutive elements (fixed window) | O(n) | built |
| [`longestsubstringwithoutrepeats/`](longestsubstringwithoutrepeats/README.md) | `longest_substring_without_repeats` | grow the right end, jump the left end past a repeat | O(n) | built |
| [`minimumwindowsubstring/`](minimumwindowsubstring/README.md) | `minimum_window_substring` | shortest window containing every character of a pattern, with multiplicity | O(n + m) | built |
