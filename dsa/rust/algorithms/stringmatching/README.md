# String matching (Rust)

Find occurrences of a pattern (or palindromes) in a text faster than checking every position from scratch.

Every algorithm gets its own folder here (`<algorithm>/mod.rs` + `README.md`) and is
declared with `pub mod <algorithm>;` in [`mod.rs`](mod.rs).

| Folder | Algorithm | What it does | Time | Status |
|---|---|---|---|---|
| `naive/` | Naive matching | try every alignment of the pattern | O(n · m) | coming |
| `kmp/` | Knuth-Morris-Pratt | reuse a failure table so the text pointer never moves back | O(n + m) | coming |
| `rabinkarp/` | Rabin-Karp | rolling hash of each window, verify on hash match | O(n + m) average | coming |
| `zalgorithm/` | Z-algorithm | Z-array of pattern + separator + text | O(n + m) | coming |
| `manacher/` | Manacher | longest palindromic substring in linear time | O(n) | coming |
