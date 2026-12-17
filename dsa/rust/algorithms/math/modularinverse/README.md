# Modular inverse (Rust)

`mod_inverse` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `math_modularinverse`.

```bash
cd dsa/rust
cargo run --example math_modularinverse    # or: make run EXAMPLE=math_modularinverse
```

## What it is

The `x` in `[1, m)` with `a · x ≡ 1 (mod m)`: what "dividing by `a`" means in modular arithmetic.
`3 · 4 = 12 ≡ 1 (mod 11)`, so the inverse of 3 mod 11 is 4. It exists exactly when
`gcd(a, m) = 1`; `2` has no inverse mod 4.

## How it works

**Extended Euclid** runs Euclid's algorithm on `(m, a mod m)` and carries, next to every remainder
`r`, a coefficient `s` with `s · a ≡ r (mod m)`:

```text
(r0, s0) = (m, 0)      (r1, s1) = (a mod m, 1)
while r1 != 0:
    q = r0 / r1
    (r0, r1) = (r1, r0 − q·r1)
    (s0, s1) = (s1, s0 − q·s1)
```

At the end `r0 = gcd(a, m)`. If it is 1, then `s0 · a ≡ 1`; `s0` may be negative, so it is reduced
into `[0, m)`. A negative `a` is reduced first. Coefficients are `i128`, so no `i64` input
overflows.

For a prime `m`, Fermat's little theorem gives the same answer: `a^(m−2) mod m`
([fast power](../fastpower/README.md)). Extended Euclid also works for composite `m`.

## Complexity

| | |
|---|---|
| Time | O(log m) |
| Extra space | O(1) |

## When to use it

Division modulo a prime (combinatorics `n choose k mod p`), RSA private keys (`d = e⁻¹ mod φ(n)`),
the Chinese remainder theorem, affine ciphers, solving `a·x ≡ b (mod m)`.

## Usage

```rust
use dsa::algorithms::math::modularinverse::mod_inverse;

assert_eq!(mod_inverse(3, 11)?, 4);
assert_eq!(mod_inverse(-3, 11)?, 7);
assert!(mod_inverse(2, 4).is_err()); // gcd(2, 4) = 2
assert!(mod_inverse(5, 1).is_err()); // modulus below 2
```

## Common mistakes

* Returning the raw, possibly negative coefficient (`-3 mod 11` must give 7, not −4).
* Returning 0 or 1 instead of failing when `gcd(a, m) != 1`.
* Using Fermat's `a^(m−2)` for a composite modulus.
* Overflow in `q · s1` with 64-bit moduli (this version uses `i128`).

## Related lessons

[gcdlcm](../gcdlcm/README.md), [fastpower](../fastpower/README.md), [sieve](../sieve/README.md).
