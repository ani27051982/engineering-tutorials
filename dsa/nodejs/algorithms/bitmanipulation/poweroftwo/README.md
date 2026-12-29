# Power of two

Decide whether an integer is a power of two in O(1).

File: [`power-of-two.js`](power-of-two.js) · API: `isPowerOfTwo(n)` → boolean, for 32-bit signed `n`

## How it works
1. A power of two has exactly one set bit: `8 = 0b1000`.
2. `n - 1` flips that bit off and every bit below it on: `7 = 0b0111`.
3. So `n & (n - 1) === 0` exactly when `n` has at most one set bit. Requiring `n > 0` first rules
   out 0 (no set bits) and negative numbers.

## Complexity
Time O(1), space O(1).

## When to use it
- Validating sizes for structures that need powers of two (ring buffers with mask indexing, FFT,
  hash tables that use `hash & (capacity - 1)`).
- Rounding up to a power of two is the companion trick (fill bits below the top one, add 1).

## Usage
```js
import { isPowerOfTwo } from './power-of-two.js';

isPowerOfTwo(1);         // true (2^0)
isPowerOfTwo(1024);      // true
isPowerOfTwo(0);         // false
isPowerOfTwo(-(2 ** 31));  // false (JavaScript rejects -2 ** 31 without the parentheses)
```

## Common mistakes
- Dropping `n > 0`: then 0 counts as a power of two.
- Writing `n & n - 1 === 0` without parentheses: `===` binds tighter than `&` in JavaScript, Java and
  C, so it computes `n & ((n - 1) === 0)`: in JS that is `n & true` or `n & false`, so only `n = 1`
  passes and 2, 4, 8 are rejected.
- Using floating-point `Math.log2(n) % 1 === 0`: rounding errors for large values.

## How to run
`power-of-two.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/bitmanipulation/poweroftwo/power-of-two.js
```

## Related lessons
[countsetbits](../countsetbits/README.md), [fastpower](../../math/fastpower/README.md).
