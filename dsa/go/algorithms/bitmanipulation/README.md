# Bit manipulation (Go)

Use the binary representation of integers directly with AND (`&`), OR
(`|`), XOR (`^`) and shifts. Two identities carry most of this category:
`n & (n - 1)` clears the lowest set bit, and `x ^ x = 0`. Inputs stay within
32-bit signed range so that every language of the tutorial (R included)
behaves the same. Each algorithm is its own package with code, unit tests,
a runnable `example_test.go` and a README.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Count set bits | [`countsetbits/`](countsetbits/README.md) | popcount with Kernighan's `n &= n - 1`, 0 <= n < 2^31 | O(set bits) | O(1) |
| Power of two check | [`poweroftwo/`](poweroftwo/README.md) | `n > 0 && n & (n-1) == 0` | O(1) | O(1) |
| Single number (XOR) | [`singlenumber/`](singlenumber/README.md) | the value without a twin, XOR of everything | O(n) | O(1) |
| Subsets as bit masks | [`bitmasksubsets/`](bitmasksubsets/README.md) | all 2^n subsets in mask order, at most 20 items | O(n * 2^n) | O(n * 2^n) |
