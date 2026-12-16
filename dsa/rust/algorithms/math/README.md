# Math (Rust)

Number theory building blocks that other algorithms rely on: hashing (Rabin-Karp), cryptography
(RSA, Diffie-Hellman), fractions and periodic scheduling.

Every algorithm has its own folder (`<algorithm>/mod.rs` + `README.md`), declared with
`pub mod <algorithm>;` in [`mod.rs`](mod.rs).

| Folder | Functions | What it does | Time | Status |
|---|---|---|---|---|
| [`gcdlcm/`](gcdlcm/README.md) | `gcd`, `lcm` | Euclid's algorithm; lcm(a, b) = \|a\| / gcd(a, b) · \|b\| | O(log min(\|a\|, \|b\|)) | built |
| [`sieve/`](sieve/README.md) | `sieve` | all primes up to n | O(n log log n) | built |
| [`fastpower/`](fastpower/README.md) | `fast_power` | a^b (mod m) by repeated squaring | O(log b) | built |
| [`modularinverse/`](modularinverse/README.md) | `mod_inverse` | x with a·x ≡ 1 (mod m) via extended Euclid | O(log m) | built |
