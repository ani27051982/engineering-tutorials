# Math (R)

Number theory building blocks used across algorithms and cryptography.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| gcdlcm | greatest common divisor (Euclid) and least common multiple | O(log min(a, b)) | coming |
| sieve | all primes up to n (Sieve of Eratosthenes) | O(n log log n) | coming |
| fastpower | a^b (mod m) by repeated squaring | O(log b) | coming |
| modularinverse | x with a·x ≡ 1 (mod m), extended Euclid | O(log m) | coming |

Nothing is built here yet: this folder only reserves the category so
that lessons can be added without editing any shared file.

## Adding an algorithm here
Create `algorithms/math/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_math_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
