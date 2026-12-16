# Math and number theory

Classic number-theory routines on integers. (The folder is `algorithms/math`; inside the package, `import math` still means the standard library.)

No algorithm in this category is built yet. Each one will get its own folder
`algorithms/math/<algorithm>/` with code and a README.

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| gcdlcm | coming | greatest common divisor by Euclid's algorithm; lcm = a / gcd · b | O(log min(a, b)) | O(1) |
| sieve | coming | Sieve of Eratosthenes: all primes up to n | O(n log log n) | O(n) |
| fastpower | coming | a^b (mod m) by repeated squaring | O(log b) | O(1) |
| modularinverse | coming | x with a · x ≡ 1 (mod m), by the extended Euclidean algorithm | O(log m) | O(1) |
