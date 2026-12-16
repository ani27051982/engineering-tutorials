# Bit manipulation

Use the binary representation of integers directly. JavaScript's bitwise operators
(`& | ^ ~ << >> >>>`) convert their operands to **32-bit signed integers**, so every lesson here
works on values in `[-2^31, 2^31 - 1]` and checks its range where wrapping would be wrong.
Watch the precedence: `===` binds tighter than `&`, so always parenthesise `(x & y) === 0`.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Count set bits | [countsetbits](countsetbits/README.md) | Kernighan: `x &= x - 1` clears the lowest set bit | O(set bits) | O(1) |
| Power of two | [poweroftwo](poweroftwo/README.md) | `x > 0 && (x & (x - 1)) === 0` | O(1) | O(1) |
| Single number | [singlenumber](singlenumber/README.md) | XOR of all values cancels the pairs | O(n) | O(1) |
| Bitmask subsets | [bitmasksubsets](bitmasksubsets/README.md) | enumerate subsets as integers 0 .. 2^n - 1 | O(n · 2^n) | O(n · 2^n) output |

Adding one: create `<algorithm>/` with the code, `index.js` and `README.md`, then add
`export * from './<algorithm>/index.js';` to this folder's [`index.js`](index.js) and add its row
above. See "Adding a lesson" in [`../../README.md`](../../README.md).
