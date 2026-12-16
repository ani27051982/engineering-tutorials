# Math and number theory

Classic number-theory routines on integers. (The folder is `algorithms/math`; inside the package, `import math` still means the standard library.)

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [gcdlcm](gcdlcm/README.md) | ready | `gcd(a, b)` by Euclid's algorithm; `lcm(a, b)` = \|a\| / gcd · \|b\| | O(log min(a, b)) | O(1) |
| [sieve](sieve/README.md) | ready | `sieve(n)`: Sieve of Eratosthenes, all primes up to n | O(n log log n) | O(n) |
| [fastpower](fastpower/README.md) | ready | `fast_power(base, exp, mod)`: base^exp (mod m) by repeated squaring | O(log exp) | O(1) |
| [modularinverse](modularinverse/README.md) | ready | `mod_inverse(a, m)`: x with a · x ≡ 1 (mod m), by the extended Euclidean algorithm | O(log m) | O(1) |

## Usage
```python
from algorithms.math.fastpower import fast_power
from algorithms.math.gcdlcm import gcd
from algorithms.math.sieve import sieve

assert gcd(12, 18) == 6
assert sieve(10) == [2, 3, 5, 7]
assert fast_power(2, 10, 1000) == 24
```
