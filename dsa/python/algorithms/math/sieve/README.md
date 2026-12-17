# Sieve of Eratosthenes

## What it is
All primes up to `n`, by crossing out multiples instead of testing each number.

```python
sieve(n: int) -> list[int]   # ascending; n < 2 (negatives too) -> []
```

No errors.

## How it works
1. Mark `0..n` as prime, except 0 and 1.
2. For `p = 2, 3, ...` while `p · p <= n`: if `p` is still marked, cross out
   `p·p, p·p + p, p·p + 2p, ... <= n`.
3. The numbers still marked are the primes.

Why start at `p·p`? A smaller multiple `k·p` (`k < p`) has a prime factor below `p` and
was already crossed out. Why stop at `sqrt(n)`? A composite `<= n` has a factor `<= sqrt(n)`.

```
n = 30:  p = 2 crosses 4 6 8 ... 30
         p = 3 crosses 9 15 21 27 (12, 18, ... already gone)
         p = 5 crosses 25
         primes: 2 3 5 7 11 13 17 19 23 29
```

## Complexity
O(n log log n) time, O(n) space.

## When to use it
* Many primality queries or all primes below a bound (up to ~10^8 in memory).
* A smallest-prime-factor sieve (store the factor instead of a bool) factorises any
  number `<= n` in O(log n).
* For a single large number use trial division up to `sqrt(n)` or Miller-Rabin;
  for huge ranges use a segmented sieve.

## Usage
```python
from algorithms.math.sieve import sieve

assert sieve(30) == [2, 3, 5, 7, 11, 13, 17, 19, 23, 29]
assert sieve(1) == []
assert sieve(97)[-1] == 97
```

## Common mistakes
* Allocating `n` entries instead of `n + 1`, so `n` itself is never reported (`sieve(97)`).
* Allocating before checking `n < 2` (a negative size).
* Starting the crossing at `2·p`: still correct, just slower.

## How to run
Run the demo in `main()` at the end of `sieve.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.math.sieve.sieve
```

## Related lessons
[GCD and LCM](../gcdlcm/README.md), [fast power](../fastpower/README.md).
