# Bit manipulation

Use the binary representation of integers directly (JavaScript bitwise operators work on 32-bit integers).

No lesson is built yet in Node.js; every row below is coming.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Count set bits | `countsetbits/` (coming) | Kernighan: x &= x - 1 clears the lowest set bit | O(set bits) | O(1) |
| Power of two | `poweroftwo/` (coming) | x > 0 && (x & (x - 1)) === 0 | O(1) | O(1) |
| Single number | `singlenumber/` (coming) | XOR of all values cancels the pairs | O(n) | O(1) |
| Bitmask subsets | `bitmasksubsets/` (coming) | enumerate subsets as integers 0 .. 2^n - 1 | O(n * 2^n) | O(n) |

Adding one: create `<algorithm>/` with the code, `index.js` and `README.md`, then add
`export * from './<algorithm>/index.js';` to this folder's [`index.js`](index.js) and turn its row
above into a link. See "Adding a lesson" in [`../../README.md`](../../README.md).
