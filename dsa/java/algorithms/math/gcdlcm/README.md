# GCD and LCM (`GcdLcm`)

`gcd(a, b)`: the greatest common divisor, by Euclid's algorithm. `lcm(a, b)`: the least common
multiple, computed from the gcd. Both are always `>= 0` and accept negatives.

## How it works
**gcd**: any number dividing `a` and `b` also divides `a mod b`, so
`gcd(a, b) = gcd(b, a mod b)`; repeat until the second number is 0. Work on absolute values so
the result is non-negative. `gcd(a, 0) = |a|`, `gcd(0, 0) = 0`.
```
gcd(48, 18) → gcd(18, 12) → gcd(12, 6) → gcd(6, 0) = 6
```
**lcm**: `0` if either is 0, else `|a| / gcd(a, b) · |b|`. Divide **before** multiplying so the
intermediate value is never larger than the result.

## Complexity
| Time | Space |
|---|---|
| O(log min(\|a\|, \|b\|)) (remainders shrink like Fibonacci numbers, Lamé) | O(1) |

## When to use it
- Reducing fractions, aligning periods (two cycles meet every `lcm` steps), checking whether a
  modular inverse exists (`gcd == 1`), the step size of lattice points on a segment.
- `java.math.BigInteger.gcd` for numbers beyond `long`.

## Usage
```java
import algorithms.math.gcdlcm.GcdLcm;

GcdLcm.gcd(12, 18);           // 6
GcdLcm.gcd(-12, 18);          // 6
GcdLcm.lcm(123456, 789012);   // 8117355456 (does not fit in an int)
GcdLcm.lcm(0, 5);             // 0
```
There are no error cases (`Long.MIN_VALUE` is outside the supported range: its absolute value
does not fit in a `long`).

## Common mistakes
- A negative gcd because `%` keeps the dividend's sign.
- `a * b / gcd` overflowing before the division (in 32-bit, 123456 · 789012 overflows).
- Dividing by `gcd(0, 0) = 0` in `lcm(0, 0)`.

## How to run
`GcdLcm` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.math.gcdlcm.GcdLcm
# or, without make:
mvn -q compile && java -cp target/classes algorithms.math.gcdlcm.GcdLcm
```

## Related lessons
- [modularinverse](../modularinverse/README.md): the *extended* Euclidean algorithm.
- [fastpower](../fastpower/README.md): the other workhorse of modular arithmetic.
