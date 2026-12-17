# Sieve of Eratosthenes (`Sieve`)

All primes `<= n`, ascending. `n < 2` (including negative `n`) gives `[]`.

## How it works
1. Mark every number `2..n` as "maybe prime".
2. For `p = 2, 3, …` while `p · p <= n`: if `p` is still marked, it is prime; cross out its
   multiples starting at `p · p` (smaller multiples `k · p` with `k < p` were already crossed
   out by a prime factor of `k`).
3. Every number still marked is prime. `n` itself is included.

## Complexity
| Time | Space |
|---|---|
| O(n log log n) (n/2 + n/3 + n/5 + … over primes) | O(n) |

## When to use it
- Many primality questions up to a few hundred million: build the table once, answer each in O(1).
  Store the smallest prime factor instead of a boolean to factorise any number `<= n` in O(log n).
- For one large number use trial division up to √n or Miller-Rabin; for primes in a far range
  `[L, R]`, a segmented sieve.

## Usage
```java
import algorithms.math.sieve.Sieve;

Sieve.sieve(30); // [2, 3, 5, 7, 11, 13, 17, 19, 23, 29]
Sieve.sieve(97); // ... ends with 97 (n is inclusive)
Sieve.sieve(-5); // []
```
There are no error cases.

## Common mistakes
- `< n` instead of `<= n`, dropping `n` when it is prime.
- Allocating `new boolean[n + 1]` for a negative `n` (the `n < 2` check must come first).
- Starting the crossing out at `2p` (correct but slower) or `p · p` overflowing in `int`.

## How to run
`Sieve` has a `main` that demonstrates this lesson and prints each step. From the repository root:
```bash
cd dsa/java
make run CLASS=algorithms.math.sieve.Sieve
# or, without make:
mvn -q compile && java -cp target/classes algorithms.math.sieve.Sieve
```

## Related lessons
- [gcdlcm](../gcdlcm/README.md): coprimality instead of primality.
- [modularinverse](../modularinverse/README.md): inverses exist for every non-zero value mod a prime.
