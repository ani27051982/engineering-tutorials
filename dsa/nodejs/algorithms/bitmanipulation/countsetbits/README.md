# Count set bits (Kernighan)

Count how many bits of an integer are 1 (its *population count* or *Hamming weight*).

File: [`count-set-bits.js`](count-set-bits.js) · API: `countSetBits(n)` → number, for `0 <= n < 2^31`

## How it works
1. `n - 1` turns the lowest 1 bit of `n` into 0 and every 0 below it into 1.
   So `n & (n - 1)` is `n` with its lowest set bit cleared: `0b10110 & 0b10101 = 0b10100`.
2. Repeat until `n` is 0, counting the steps: one step per set bit.

## Complexity
| method | time | space |
|---|---|---|
| Kernighan (this lesson) | O(set bits) | O(1) |
| check every bit | O(word size) | O(1) |
| lookup table / hardware `popcnt` | O(1) | O(table) |

## When to use it
- Hamming distance (`countSetBits(a ^ b)`), counting elements of a bitmask set, parity, bitboards.
- In production JS, sparse inputs are fast with this loop; dense ones may prefer the SWAR formula.

## Usage
```js
import { countSetBits } from './count-set-bits.js';

countSetBits(0);            // 0
countSetBits(0b1011);       // 3
countSetBits(2 ** 31 - 1);  // 31
countSetBits(-1);           // throws RangeError
```

## Common mistakes
- Right-shifting with `>>` on a negative number: the sign bit is copied in forever, an infinite loop
  (`>>>` or a range check avoids it).
- Forgetting that JS bitwise operators truncate to 32 bits: `2 ** 32 & 1` is 0.
- `n & n - 1` written without understanding precedence (fine here, `-` binds tighter, but see
  [poweroftwo](../poweroftwo/README.md) for where it bites).

## How to run
`count-set-bits.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/bitmanipulation/countsetbits/count-set-bits.js
```

## Related lessons
[poweroftwo](../poweroftwo/README.md), [singlenumber](../singlenumber/README.md),
[bitmasksubsets](../bitmasksubsets/README.md).
