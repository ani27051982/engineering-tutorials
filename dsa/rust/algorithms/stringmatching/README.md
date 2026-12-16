# String matching (Rust)

Find occurrences of a pattern (or palindromes) in a text faster than checking every position from
scratch. The four search lessons share one contract, `<name>_search(text, pattern)`: every start
index, ascending, **overlapping matches included**, `[]` when the pattern is longer than the text,
and the shared `EmptyPattern` error (declared in [`mod.rs`](mod.rs)) for an empty pattern. They
work on bytes; the course's strings are ASCII.

Every algorithm has its own folder (`<algorithm>/mod.rs` + `README.md`), declared with
`pub mod <algorithm>;` in [`mod.rs`](mod.rs).

| Folder | Functions | What it does | Time | Status |
|---|---|---|---|---|
| [`naive/`](naive/README.md) | `naive_search` | try every alignment of the pattern | O(n · m) | built |
| [`kmp/`](kmp/README.md) | `prefix_function`, `kmp_search` | reuse the prefix function so the text is read once | O(n + m) | built |
| [`rabinkarp/`](rabinkarp/README.md) | `rabin_karp_hash`, `rabin_karp_search` | rolling hash of each window, verify on a hash match | O(n + m) expected, O(n · m) worst | built |
| [`zalgorithm/`](zalgorithm/README.md) | `z_array`, `z_search` | Z-array of pattern + text (no separator) | O(n + m) | built |
| [`manacher/`](manacher/README.md) | `manacher` | longest palindromic substring in linear time | O(n) | built |
