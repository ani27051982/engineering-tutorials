# Fast power (modular exponentiation)

## What it is
`base^exp mod m` in O(log exp) multiplications instead of `exp`, by repeated squaring.

```python
fast_power(base: int, exp: int, mod: int) -> int   # result in [0, mod)
```

Raises `ValueError` if `exp < 0`, `mod < 1` or `mod > 94_906_265`. That cap makes
`(mod - 1)^2 < 2^53`, so the same code is exact in languages whose numbers are doubles.
A negative base is normalised; `exp = 0` gives `1 % mod` (`0^0 = 1`, anything mod 1 is 0).

## How it works
Write `exp` in binary, e.g. `13 = 1101b`, so `b^13 = b^8 · b^4 · b^1`.

1. `result = 1 % mod`, `b = base % mod`.
2. While `exp > 0`: if its lowest bit is 1, `result = result · b % mod`;
   then `b = b · b % mod` (the next power `b^2, b^4, ...`) and `exp >>= 1`.

```
3^13 mod 7:  bit 1: result = 3        b = 9 % 7 = 2
             bit 0:                   b = 4
             bit 1: result = 12 % 7 = 5,  b = 16 % 7 = 2
             bit 1: result = 10 % 7 = 3   -> 3
```

## Complexity
O(log exp) time, O(1) space.

## When to use it
* Modular arithmetic everywhere: RSA, Diffie-Hellman, hashing (`256^(m-1)` in
  [Rabin-Karp](../../stringmatching/rabinkarp/README.md)), Fermat's inverse `a^(p-2) mod p`.
* The same idea powers matrices: Fibonacci in O(log n) via `[[1,1],[1,0]]^n`.
* In Python just call `pow(base, exp, mod)`.

## Usage
```python
from algorithms.math.fastpower import fast_power

assert fast_power(2, 10, 1000) == 24
assert fast_power(-2, 3, 5) == 2      # -8 mod 5
assert fast_power(7, 0, 1) == 0       # anything mod 1 is 0
```

## Common mistakes
* A negative result for a negative base in languages where `%` keeps the sign.
* Returning 1 for `exp = 0` even when `mod = 1`.
* Overflow of `b * b` when the modulus is too large for the integer type.

## How to run
Run the demo in `main()` at the end of `fast_power.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.math.fastpower.fast_power
```

## Related lessons
[Modular inverse](../modularinverse/README.md), [GCD and LCM](../gcdlcm/README.md),
[power of two](../../bitmanipulation/poweroftwo/README.md).
