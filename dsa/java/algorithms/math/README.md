# Math

Number-theory building blocks used across algorithms and cryptography. Nothing is built yet in Java; each algorithm will get its own folder
(`algorithms.math.<folder>.<Class>`) with code, a README and tests.

| Folder | Summary | Time | Space | Status |
|---|---|---|---|---|
| gcdlcm | Euclid's algorithm; lcm from gcd | O(log min(a, b)) | O(1) | coming |
| sieve | all primes up to n (sieve of Eratosthenes) | O(n log log n) | O(n) | coming |
| fastpower | exponentiation by squaring (optionally modular) | O(log e) | O(1) | coming |
| modularinverse | inverse mod m by extended Euclid or Fermat | O(log m) | O(1) | coming |
