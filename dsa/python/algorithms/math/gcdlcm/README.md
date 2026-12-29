# GCD and LCM

## What it is
* `gcd(a, b)`: the greatest integer dividing both. `gcd(12, 18) = 6`.
* `lcm(a, b)`: the smallest positive integer divisible by both, or 0 if either is 0.
  `lcm(12, 18) = 36`.

```python
gcd(a: int, b: int) -> int   # >= 0; gcd(0, 0) = 0, gcd(a, 0) = |a|
lcm(a: int, b: int) -> int   # >= 0; 0 if either is 0
```

Negative inputs are allowed. No errors.

## How it works
**Euclid's algorithm.** Any common divisor of `a` and `b` also divides `a mod b`
(= `a - q·b`), and the other way round, so `gcd(a, b) = gcd(b, a mod b)`. Repeat until the
second number is 0; the first is the answer. Take absolute values first.

```
gcd(48, 18) -> gcd(18, 12) -> gcd(12, 6) -> gcd(6, 0) = 6
```

**LCM** from `gcd · lcm = |a · b|`: compute `|a| // gcd(a, b) * |b|`, dividing first so the
intermediate value never exceeds the answer.

## Complexity
O(log min(|a|, |b|)) steps (worst case: consecutive Fibonacci numbers), O(1) space.

## When to use it
* Reducing fractions, aspect ratios, step sizes.
* `lcm` of periods: when do cyclic events coincide?
* As the base of the [modular inverse](../modularinverse/README.md) (extended Euclid).
* In production: `math.gcd` and `math.lcm`.

## Usage
```python
from algorithms.math.gcdlcm import gcd, lcm

assert gcd(12, 18) == 6
assert gcd(-12, 18) == 6
assert lcm(123456, 789012) == 8117355456
assert lcm(0, 5) == 0
```

## Common mistakes
* A negative gcd because `%` keeps the dividend's sign in C, Java, Go and JS.
* `a * b / gcd` overflows fixed-width integers even when the lcm fits.
* Dividing by `gcd(0, 0) = 0` in `lcm(0, 0)`.

## How to run
Run the demo in `main()` at the end of `gcd_lcm.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.math.gcdlcm.gcd_lcm
```

## Related lessons
[Modular inverse](../modularinverse/README.md), [fast power](../fastpower/README.md),
[sieve](../sieve/README.md).
