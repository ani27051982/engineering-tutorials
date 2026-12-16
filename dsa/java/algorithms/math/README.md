# Math

Number-theory building blocks used across algorithms and cryptography. All of them work on `long` and keep intermediate values in range (divide before multiplying, reduce after every product). Each algorithm lives in its own folder (`algorithms.math.<folder>.<Class>`) with code, a README and tests.

| Folder | Class | Summary | Time | Space | Status |
|---|---|---|---|---|---|
| [gcdlcm](gcdlcm/README.md) | `GcdLcm` | Euclid's algorithm; lcm from gcd (divide first) | O(log min(a, b)) | O(1) | done |
| [sieve](sieve/README.md) | `Sieve` | all primes up to n (sieve of Eratosthenes) | O(n log log n) | O(n) | done |
| [fastpower](fastpower/README.md) | `FastPower` | modular exponentiation by squaring | O(log e) | O(1) | done |
| [modularinverse](modularinverse/README.md) | `ModularInverse` | inverse mod m by the extended Euclidean algorithm | O(log m) | O(1) | done |

Tests: one unit test class per lesson in `tests/unit/algorithms/math/<folder>/`; the `math.json` fixture in `tests/regression/algorithms/MathFixturesTest.java`; named bug regressions in `tests/regression/algorithms/MathNamedBugsTest.java`; cross-checks in `tests/integration/AlgorithmsMore*Test.java`.
