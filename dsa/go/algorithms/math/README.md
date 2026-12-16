# Math (Go)

Number-theory building blocks used across algorithms and cryptography:
divisibility, primes and modular arithmetic. The integers are `int64`;
moduli are kept small enough that every language of the tutorial (including
the float-based R and JavaScript ones) computes exactly the same results.
Each algorithm is its own package with code, unit tests, a runnable
`example_test.go` and a README.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| GCD and LCM (Euclid) | [`gcdlcm/`](gcdlcm/README.md) | non-negative gcd and lcm, divide before multiplying | O(log min(a, b)) | O(1) |
| Sieve of Eratosthenes | [`sieve/`](sieve/README.md) | all primes <= n, crossing out from p*p | O(n log log n) | O(n) |
| Fast exponentiation (square and multiply) | [`fastpower/`](fastpower/README.md) | base^exp mod m in [0, m), negative base normalised | O(log exp) | O(1) |
| Modular inverse | [`modularinverse/`](modularinverse/README.md) | x in [1, m) with a*x ≡ 1, extended Euclid | O(log m) | O(1) |
