# Math (R)

Number theory building blocks used across algorithms and cryptography. Results are doubles, exact for whole numbers up to 2^53.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [gcdlcm](gcdlcm/README.md) | greatest common divisor (Euclid) and least common multiple (`gcd`, `lcm`) | O(log min(a, b)) | built |
| [sieve](sieve/README.md) | all primes up to n (Sieve of Eratosthenes) (`sieve`) | O(n log log n) | built |
| [fastpower](fastpower/README.md) | a^b mod m by repeated squaring (`fast_power`) | O(log b) | built |
| [modularinverse](modularinverse/README.md) | x with a·x ≡ 1 (mod m), extended Euclid (`mod_inverse`) | O(log m) | built |

## Adding an algorithm here
Create `algorithms/math/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_math_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
