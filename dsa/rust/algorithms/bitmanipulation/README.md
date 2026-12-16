# Bit manipulation (Rust)

Answer questions about integers with bitwise operators (AND, OR, XOR, shifts) instead of arithmetic or loops over digits.

Every algorithm gets its own folder here (`<algorithm>/mod.rs` + `README.md`) and is
declared with `pub mod <algorithm>;` in [`mod.rs`](mod.rs).

| Folder | Algorithm | What it does | Time | Status |
|---|---|---|---|---|
| `countsetbits/` | Count set bits | number of 1 bits (Brian Kernighan's trick) | O(set bits) | coming |
| `poweroftwo/` | Power of two | n > 0 and n & (n - 1) == 0 | O(1) | coming |
| `singlenumber/` | Single number | the element that appears once when all others appear twice, by XOR | O(n) | coming |
| `bitmasksubsets/` | Bitmask subsets | enumerate subsets of n items as the integers 0..2ⁿ | O(n · 2ⁿ) | coming |
