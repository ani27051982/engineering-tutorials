# Sliding window (Rust)

Keep a contiguous window over a sequence and slide its ends forward, updating the answer incrementally instead of recomputing it.

Every algorithm gets its own folder here (`<algorithm>/mod.rs` + `README.md`) and is
declared with `pub mod <algorithm>;` in [`mod.rs`](mod.rs).

| Folder | Algorithm | What it does | Time | Status |
|---|---|---|---|---|
| `maxsumsubarray/` | Maximum sum subarray of size k | best sum of k consecutive elements | O(n) | coming |
| `longestsubstringwithoutrepeats/` | Longest substring without repeating characters | grow the right end, shrink the left on a repeat | O(n) | coming |
| `minimumwindowsubstring/` | Minimum window substring | shortest window containing every character of a pattern | O(n + m) | coming |
