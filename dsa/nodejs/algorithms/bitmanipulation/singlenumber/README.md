# Single number (XOR)

Every value in the list appears exactly twice, except one. Find it in O(n) time and O(1) space.

File: [`single-number.js`](single-number.js) · API: `singleNumber(nums)` → the lonely value

## How it works
1. XOR has three useful properties: `x ^ x = 0`, `x ^ 0 = x`, and the order does not matter.
2. XOR all values together starting from 0. Each pair cancels to 0; the lonely value remains.

`[4, 1, 2, 1, 2]` → `4 ^ 1 ^ 2 ^ 1 ^ 2 = 4 ^ (1 ^ 1) ^ (2 ^ 2) = 4`.

## Complexity
| method | time | space |
|---|---|---|
| XOR (this lesson) | O(n) | O(1) |
| hash map of counts | O(n) | O(n) |
| sort and scan | O(n log n) | O(1)–O(n) |

## When to use it
- "Find the unpaired element": missing number in `0..n` (XOR with the indices), parity checks,
  simple checksums.
- If values appear three times except one, count each bit modulo 3 instead.

## Usage
```js
import { singleNumber } from './single-number.js';

singleNumber([2, 2, 1]);          // 1
singleNumber([4, 1, 2, 1, 2]);    // 4
singleNumber([-3, 7, 7]);         // -3
singleNumber([]);                 // throws RangeError
```

## Common mistakes
- Starting the accumulator at `nums[0]` and then looping over *all* values: `nums[0]` cancels itself.
- Expecting it to work when values appear an odd number of times other than once.
- Values beyond 32 bits in JavaScript: `^` truncates them.

## How to run
`single-number.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/bitmanipulation/singlenumber/single-number.js
```

## Related lessons
[countsetbits](../countsetbits/README.md), [bitmasksubsets](../bitmasksubsets/README.md).
