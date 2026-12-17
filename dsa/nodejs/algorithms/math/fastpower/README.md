# Fast power (modular exponentiation)

Compute `base^exp mod m` with O(log exp) multiplications instead of `exp` of them.

File: [`fast-power.js`](fast-power.js) · API: `fastPower(base, exp, mod)` → value in `[0, mod)`

## How it works
1. Write the exponent in binary: `13 = 1101₂`, so `b^13 = b^8 · b^4 · b^1`.
2. Keep `b` = `base^(2^k)`: square it at every step (`b^1, b^2, b^4, b^8, ...`).
3. When bit `k` of the exponent is 1, multiply the result by the current `b`.
4. Reduce modulo `mod` after every multiplication so numbers never grow.
5. Normalise a negative base into `[0, mod)` first; `exp = 0` gives `1 % mod`.

`fastPower(2, 10, 1000)`: 2^10 = 1024 → **24**.

## Complexity
| method | multiplications | space |
|---|---|---|
| square-and-multiply | O(log exp) | O(1) |
| repeated multiplication | O(exp) | O(1) |

## Number range in JavaScript
Products of two residues must stay below 2^53 to be exact, so the modulus is limited to
94,906,265 (`(m - 1)^2 < 2^53`). For bigger moduli use `BigInt`
(`(b * b) % m` with `bigint` values) or Montgomery multiplication.

## When to use it
- Modular arithmetic everywhere: RSA and Diffie-Hellman, hashing, Fermat's little theorem
  (`a^(p-2) mod p` is the inverse of `a` for prime `p`), counting problems "mod 1e9+7".
- Matrix power for linear recurrences (Fibonacci in O(log n)) uses the same loop with matrices.

## Usage
```js
import { fastPower } from './fast-power.js';

fastPower(2, 10, 1000);   // 24
fastPower(-2, 3, 5);      // 2 (-8 mod 5)
fastPower(0, 0, 7);       // 1
fastPower(5, 3, 1);       // 0
fastPower(2, -1, 5);      // throws RangeError
```

## Common mistakes
- A negative result for a negative base (JS `%` keeps the sign).
- Returning 1 for `exp = 0` when `mod = 1` (should be 0).
- Multiplying two residues near 10^9 in plain JS numbers: the product exceeds 2^53 and loses digits.
- Using `exp >>= 1` on exponents of 2^31 or more (32-bit truncation in JS).

## How to run
`fast-power.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/math/fastpower/fast-power.js
```

## Related lessons
[modularinverse](../modularinverse/README.md), [gcdlcm](../gcdlcm/README.md),
[fibonacci](../../dynamicprogramming/fibonacci/README.md).
