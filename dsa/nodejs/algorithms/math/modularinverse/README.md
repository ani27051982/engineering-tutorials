# Modular inverse

The inverse of `a` modulo `m` is the `x` in `[1, m)` with `a · x ≡ 1 (mod m)`, the modular version
of `1 / a`. It exists exactly when `gcd(a, m) = 1`.

File: [`modular-inverse.js`](modular-inverse.js) · API: `modInverse(a, m)` → `x`

## How it works (extended Euclid)
1. Run Euclid's algorithm on `(a mod m, m)`, and alongside each remainder `r` track a coefficient
   `s` with the invariant `r ≡ s · a (mod m)`. Start with `(a, s=1)` and `(m, s=0)`.
2. Each step `q = floor(oldR / r)` updates both pairs the same way:
   `(oldR, r) ← (r, oldR - q·r)`, `(oldS, s) ← (s, oldS - q·s)`.
3. When `r` reaches 0, `oldR = gcd(a, m)`. If it is 1, then `oldS · a ≡ 1`: `oldS` is the inverse,
   after moving it into `[0, m)` (it is often negative). Otherwise there is no inverse.

`modInverse(3, 11)` = 4, since 3 · 4 = 12 ≡ 1 (mod 11).

## Complexity
Time O(log m), space O(1).

## When to use it
- Division under a modulus: combinatorics `n! / (k! (n-k)!) mod p`, solving `a·x ≡ b (mod m)`,
  RSA private keys, the Chinese remainder theorem.
- For a prime modulus, Fermat's little theorem also works: `a^(p-2) mod p` via
  [fastpower](../fastpower/README.md). Extended Euclid works for any modulus coprime with `a`.

## Usage
```js
import { modInverse } from './modular-inverse.js';

modInverse(3, 11);    // 4
modInverse(-3, 11);   // 7  (-3 ≡ 8, and 8 · 7 = 56 ≡ 1)
modInverse(2, 4);     // throws RangeError (gcd 2, no inverse)
```

## Common mistakes
- Returning the raw Bézout coefficient, which may be negative.
- Returning 0 or 1 when no inverse exists instead of failing.
- Forgetting to reduce a negative `a` first (JS `%` keeps the sign).
- Reducing it with `((a % m) + m) % m` when `m` is above 2^52: the sum passes 2^53 and is rounded, so
  the answer is wrong by a little. Add `m` only when the remainder is negative. `m` can then go up
  to 2^53 - 1.
- Using Fermat's theorem with a non-prime modulus.

## How to run
`modular-inverse.js` ends with a small `main()` demo that prints each step. It runs only
when the file is executed directly; importing it (as the tests and `index.js` do) prints
nothing.

```bash
cd dsa/nodejs
node algorithms/math/modularinverse/modular-inverse.js
```

## Related lessons
[gcdlcm](../gcdlcm/README.md), [fastpower](../fastpower/README.md).
