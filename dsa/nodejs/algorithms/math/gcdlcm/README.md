# GCD and LCM

The greatest common divisor (largest integer dividing both) and least common multiple
(smallest positive integer both divide).

File: [`gcd-lcm.js`](gcd-lcm.js) · API: `gcd(a, b)`, `lcm(a, b)` → non-negative integers

## How it works
**Euclid's algorithm.** Any common divisor of `a` and `b` also divides `a mod b`, and vice versa,
so `gcd(a, b) = gcd(b, a mod b)`. Repeat until the second value is 0; the first is the answer.
`gcd(48, 18)`: (48, 18) → (18, 12) → (12, 6) → (6, 0) → **6**.
Use absolute values so negative inputs give a non-negative result.

**LCM.** `gcd · lcm = |a · b|`, so `lcm = |a| / gcd · |b|`. Divide first to keep numbers small.
If either input is 0 the LCM is 0.

## Complexity
| | time | space |
|---|---|---|
| gcd | O(log min(\|a\|, \|b\|)) | O(1) |
| lcm | O(log min(\|a\|, \|b\|)) | O(1) |

(Lamé's theorem: the worst case is consecutive Fibonacci numbers.)

## When to use it
- Reducing fractions, aspect ratios, synchronising periods (two timers meet every `lcm` ticks).
- Building block for [modular inverse](../modularinverse/README.md) (extended Euclid) and many
  number-theory algorithms.

## Usage
```js
import { gcd, lcm } from './gcd-lcm.js';

gcd(12, 18);           // 6
gcd(-12, 18);          // 6
lcm(4, 6);             // 12
lcm(123456, 789012);   // 8117355456 (needs more than 32 bits)
lcm(0, 0);             // 0
```

## Common mistakes
- A negative gcd from `%` on negative numbers (JS, Java, C, Go keep the dividend's sign).
- `a * b / gcd` overflowing (32-bit) or losing precision (beyond 2^53).
- An lcm that is itself above 2^53 - 1: this version rounds it without an error. Use `BigInt` there.
- Dividing by `gcd(0, 0) = 0` in the LCM.

## How to run
`gcd-lcm.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/math/gcdlcm/gcd-lcm.js
```

## Related lessons
[modularinverse](../modularinverse/README.md), [fastpower](../fastpower/README.md), [sieve](../sieve/README.md).
