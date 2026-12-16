# Bit manipulation (Rust)

Answer questions about integers with bitwise operators (AND, OR, XOR, shifts) instead of arithmetic
or loops over digits. Two identities do most of the work: `n & (n − 1)` clears the lowest set bit,
and `x ^ x = 0`, `x ^ 0 = x`. Inputs stay in the 32-bit range where all six languages of the course
agree.

Every algorithm has its own folder (`<algorithm>/mod.rs` + `README.md`), declared with
`pub mod <algorithm>;` in [`mod.rs`](mod.rs).

| Folder | Function | What it does | Time | Status |
|---|---|---|---|---|
| [`countsetbits/`](countsetbits/README.md) | `count_set_bits` | number of 1 bits (Brian Kernighan's trick) | O(set bits) | built |
| [`poweroftwo/`](poweroftwo/README.md) | `is_power_of_two` | n > 0 and n & (n − 1) == 0 | O(1) | built |
| [`singlenumber/`](singlenumber/README.md) | `single_number` | the element that appears once when all others appear twice, by XOR | O(n) | built |
| [`bitmasksubsets/`](bitmasksubsets/README.md) | `bitmask_subsets` | enumerate subsets of n items as the integers 0..2ⁿ | O(n · 2ⁿ) | built |
