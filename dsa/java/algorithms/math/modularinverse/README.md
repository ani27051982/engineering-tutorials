# Modular inverse (`ModularInverse`)

The `x` in `[1, m)` with `a · x ≡ 1 (mod m)`: "division" in modular arithmetic. It exists exactly
when `gcd(a, m) = 1`.

## How it works
Extended Euclid tracks, next to each remainder `r`, a coefficient `s` with `r ≡ s · a (mod m)`:
1. Start with `(oldR, oldS) = (a mod m, 1)` and `(r, s) = (m, 0)`; a negative `a` is first
   reduced into `[0, m)`.
2. While `r != 0`: `q = oldR / r`; `(oldR, r) = (r, oldR - q·r)`; `(oldS, s) = (s, oldS - q·s)`.
3. Now `oldR = gcd(a, m)`. If it is not 1 there is no inverse (an error). Otherwise
   `1 ≡ oldS · a`, so `oldS` is the inverse; it can be negative, so normalise it into `[0, m)`.

`3 mod 11`: `3 · 4 = 12 ≡ 1`, so the inverse is 4.

## Complexity
| Time | Space |
|---|---|
| O(log m) | O(1) |

## When to use it
- Dividing under a modulus: `n choose k mod p`, solving `a·x ≡ b`, the Chinese remainder theorem,
  RSA key generation.
- When `m` is prime, `fastPower(a, m - 2, m)` also works; extended Euclid works for any `m`.

## Usage
```java
import algorithms.math.modularinverse.ModularInverse;

ModularInverse.modInverse(3, 11);  // 4
ModularInverse.modInverse(-3, 11); // 7  (-3 ≡ 8, and 8 · 7 = 56 ≡ 1)
ModularInverse.modInverse(2, 4);   // throws: gcd(2, 4) = 2
```
`m < 2` or `gcd(a, m) != 1` (including `a ≡ 0`) throws `IllegalArgumentException`.

## Common mistakes
- Returning the raw, possibly negative, coefficient (`-3 mod 11` must give 7).
- Returning 0 or 1 when no inverse exists instead of failing (`2 mod 4`).
- Forgetting to reduce a negative `a` first.
- Reducing it with `((a % m) + m) % m`: the sum overflows a `long` once `m` is above 2⁶².
  `Math.floorMod(a, m)` gives the same value without the addition.

## How to run
`ModularInverse` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.math.modularinverse.ModularInverse
# or, without make:
mvn -q compile && java -cp target/classes algorithms.math.modularinverse.ModularInverse
```

## Related lessons
- [gcdlcm](../gcdlcm/README.md): plain Euclid.
- [fastpower](../fastpower/README.md): the Fermat alternative for prime moduli.
