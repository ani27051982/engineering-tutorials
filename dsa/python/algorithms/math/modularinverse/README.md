# Modular inverse

## What it is
The `x` in `[1, m)` with `a · x ≡ 1 (mod m)`: "division by `a`" in arithmetic modulo `m`.
`3 · 4 = 12 ≡ 1 (mod 11)`, so the inverse of 3 mod 11 is 4. It exists exactly when
`gcd(a, m) = 1`.

```python
mod_inverse(a: int, m: int) -> int
```

Raises `ValueError` if `m < 2` or `gcd(a, m) != 1` (including `a ≡ 0`). Negative `a` is
reduced into `[0, m)` first (`-3 mod 11` → 7).

## How it works (extended Euclid)
Euclid's remainders, with coefficients carried along so that each remainder is known
as a multiple of `a` (mod `m`):

1. `old_r, r = a mod m, m` and `old_s, s = 1, 0`. Invariant: `old_r ≡ old_s · a`,
   `r ≡ s · a` (mod `m`).
2. While `r != 0`: `q = old_r // r`; `(old_r, r) = (r, old_r - q·r)`;
   `(old_s, s) = (s, old_s - q·s)`.
3. Now `old_r = gcd(a, m)`. If it is not 1, there is no inverse. Otherwise
   `old_s · a ≡ 1`, and `old_s % m` is the inverse in `[1, m)`.

```
a = 3, m = 11:  (3, 11) -> (11, 3) -> (3, 2) -> (2, 1) -> (1, 0); old_s = 4 -> 4
```

## Complexity
O(log m) time, O(1) space.

## When to use it
* Dividing under a modulus: combinations `n! / (k! (n-k)!) mod p`, hashing, CRT.
* For a prime `m`, Fermat gives `a^(m-2) mod m` with [fast power](../fastpower/README.md);
  extended Euclid works for any coprime `m`.
* In Python 3.8+: `pow(a, -1, m)`.

## Usage
```python
from algorithms.math.modularinverse import mod_inverse

assert mod_inverse(3, 11) == 4
assert mod_inverse(-3, 11) == 7
assert (10 * mod_inverse(10, 17)) % 17 == 1
```

## Common mistakes
* Returning the coefficient without normalising: it can be negative (`-3`, not `8`).
* Returning 0 or 1 when no inverse exists (`2 mod 4`) instead of failing.
* Not reducing a negative `a` first.

## How to run
Run the demo in `main()` at the end of `modular_inverse.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.math.modularinverse.modular_inverse
```

## Related lessons
[GCD and LCM](../gcdlcm/README.md), [fast power](../fastpower/README.md).
