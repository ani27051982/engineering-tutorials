# Fast power (Rust)

`fast_power` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `math_fastpower`.

```bash
cd dsa/rust
cargo run --example math_fastpower    # or: make run EXAMPLE=math_fastpower
```

## What it is

`base^exp mod m` with O(log exp) multiplications instead of `exp`, by **square-and-multiply**:
`b¹³ = b⁸ · b⁴ · b¹` because 13 is `1101` in binary. The result is always in `[0, m)`.

## How it works

1. Normalise the base into `[0, m)`: `((base % m) + m) % m` (`rem_euclid` in Rust), so a negative
   base never gives a negative result.
2. `result = 1 % m`: 1 normally, 0 when `m = 1` (everything is 0 mod 1), and `0⁰ = 1`.
3. While `exp > 0`: if the lowest bit of `exp` is set, `result = result · base mod m`; then
   `base = base² mod m` and `exp >>= 1`. After k rounds `base` holds `b^(2^k)`, so `result`
   collects exactly the powers named by the set bits of `exp`.

The modulus is limited to `1..=94_906_265` so that `(m − 1)²` stays below 2⁵³: every product is
exact even as a double, and all six languages of the course agree.

## Complexity

| | |
|---|---|
| Time | O(log exp) multiplications |
| Extra space | O(1) |

## When to use it

Modular arithmetic everywhere: RSA and Diffie-Hellman, Fermat's modular inverse
`a^(p−2) mod p`, primality tests, hashing (`256^(m−1) mod p` in Rabin-Karp), and the same idea
for matrices (Fibonacci in O(log n)) or any associative operation.

## Usage

```rust
use dsa::algorithms::math::fastpower::fast_power;

assert_eq!(fast_power(2, 10, 1000)?, 24);
assert_eq!(fast_power(-2, 3, 5)?, 2);
assert_eq!(fast_power(5, 3, 1)?, 0);
assert!(fast_power(2, -1, 5).is_err());
```

## Common mistakes

* A negative result for a negative base (`%` keeps the sign in most languages).
* Returning 1 for `exp = 0` when `m = 1`.
* Overflow of `base · base` with a large modulus (use 128-bit products or the documented limit).
* Recursing `exp` times instead of halving.

## Related lessons

[modularinverse](../modularinverse/README.md), [rabinkarp](../../stringmatching/rabinkarp/README.md),
[gcdlcm](../gcdlcm/README.md).
