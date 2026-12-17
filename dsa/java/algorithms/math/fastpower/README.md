# Fast modular exponentiation (`FastPower`)

`base^exp mod m` with O(log exp) multiplications ("square-and-multiply", binary exponentiation).
The result is in `[0, m)`.

## How it works
Write the exponent in binary: `3^13 = 3^8 · 3^4 · 3^1` because 13 = 1101₂.
1. `result = 1 % m`, `b = base` normalised into `[0, m)`.
2. While `exp > 0`: if the lowest bit of `exp` is 1, `result = result · b mod m`; then
   `b = b · b mod m` (so `b` walks through `base^1, base^2, base^4, …`) and `exp >>= 1`.
3. Reducing after every product keeps all numbers below `m²`.

Details: a negative base is normalised with `((base % m) + m) % m`; `exp = 0` gives `1 % m`, so
`0^0 = 1` and anything modulo 1 is 0.

## Complexity
| Time | Space |
|---|---|
| O(log exp) | O(1) |

## When to use it
- Modular arithmetic everywhere: RSA and Diffie-Hellman, hashing, Fermat's little theorem
  (inverse `a^(p-2) mod p`), primality tests, matrix powers for linear recurrences (Fibonacci in
  O(log n)).
- `BigInteger.modPow` for big numbers.

## Usage
```java
import algorithms.math.fastpower.FastPower;

FastPower.fastPower(2, 10, 1000); // 24 (1024 mod 1000)
FastPower.fastPower(-2, 3, 5);    // 2  (-8 mod 5, normalised)
FastPower.fastPower(0, 0, 7);     // 1
FastPower.fastPower(5, 3, 1);     // 0
```
`exp < 0`, `mod < 1` or `mod > 94,906,265` throws `IllegalArgumentException`. The upper limit
keeps `(mod - 1)²` below 2^53 so the same contract is exact in every language of this repo.

## Common mistakes
- A negative result for a negative base (`%` keeps the sign in Java).
- Returning 1 instead of 0 when `mod = 1` (start from `1 % mod`, not 1).
- Overflow in `result · b` when the modulus is too large for the integer type.

## How to run
`FastPower` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.math.fastpower.FastPower
# or, without make:
mvn -q compile && java -cp target/classes algorithms.math.fastpower.FastPower
```

## Related lessons
- [modularinverse](../modularinverse/README.md): `a^(p-2) mod p` is an inverse when `p` is prime.
- [fibonacci](../../dynamicprogramming/fibonacci/README.md): fast doubling uses the same halving idea.
