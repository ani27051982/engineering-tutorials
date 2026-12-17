# Sieve of Eratosthenes

List every prime up to `n` by crossing out multiples, instead of testing each number separately.

File: [`sieve.js`](sieve.js) · API: `sieve(n)` → primes `<= n`, ascending

## How it works
1. Start with every number from 2 to `n` marked as a candidate.
2. Take the smallest candidate `p` that has not been processed: it is prime (no smaller prime
   crossed it out).
3. Cross out `p*p, p*p + p, p*p + 2p, ...` up to `n`. Start at `p*p` because smaller multiples
   `k*p` (with `k < p`) were already crossed out by a prime factor of `k`.
4. Stop once `p*p > n`: every composite `<= n` has a prime factor `<= sqrt(n)`.
5. The numbers still marked are the primes.

`sieve(30)` → `[2, 3, 5, 7, 11, 13, 17, 19, 23, 29]`.

## Complexity
| method | time | space |
|---|---|---|
| sieve of Eratosthenes | O(n log log n) | O(n) |
| trial division of each number | O(n sqrt n) | O(1) |

## When to use it
- Many primality questions up to a known bound (precompute once, answer in O(1)).
- Prime factorisation with a "smallest prime factor" sieve, Euler's totient for a range.
- For one huge number, use a primality test (Miller-Rabin) instead; for huge ranges, a segmented sieve.

## Usage
```js
import { sieve } from './sieve.js';

sieve(30);   // [2, 3, 5, 7, 11, 13, 17, 19, 23, 29]
sieve(97);   // ends with 97 (n itself is included)
sieve(-5);   // []
```

## Common mistakes
- `< n` instead of `<= n`: misses `n` when it is prime.
- Crossing out from `2p` instead of `p*p`: correct but slower.
- Allocating `new Array(n + 1)` for a negative `n` (a `RangeError` in JS).
- Using an array of booleans per number in memory-heavy languages; a byte or bit array is enough.

## How to run
`sieve.js` ends with a small `main()` demo that prints each step. It runs only when the file
is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/math/sieve/sieve.js
```

## Related lessons
[gcdlcm](../gcdlcm/README.md), [fastpower](../fastpower/README.md).
