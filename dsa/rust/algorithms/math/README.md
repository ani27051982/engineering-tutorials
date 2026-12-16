# Math (Rust)

Number theory building blocks that other algorithms rely on.

Every algorithm gets its own folder here (`<algorithm>/mod.rs` + `README.md`) and is
declared with `pub mod <algorithm>;` in [`mod.rs`](mod.rs).

| Folder | Algorithm | What it does | Time | Status |
|---|---|---|---|---|
| `gcdlcm/` | GCD and LCM | Euclid's algorithm; lcm(a, b) = a / gcd(a, b) · b | O(log min(a, b)) | coming |
| `sieve/` | Sieve of Eratosthenes | all primes up to n | O(n log log n) | coming |
| `fastpower/` | Fast power | a^b (mod m) by repeated squaring | O(log b) | coming |
| `modularinverse/` | Modular inverse | x with a·x ≡ 1 (mod m) via extended Euclid | O(log m) | coming |
