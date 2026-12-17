# GCD and LCM (Rust)

`gcd` and `lcm` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `math_gcdlcm`.

```bash
cd dsa/rust
cargo run --example math_gcdlcm    # or: make run EXAMPLE=math_gcdlcm
```

## What it is

The **greatest common divisor** of two integers is the largest number dividing both; the **least
common multiple** is the smallest positive number both divide. Both results are `>= 0`, negatives
are allowed as inputs, and `gcd(0, 0) = 0`, `lcm(x, 0) = 0`.

## How it works

**Euclid's algorithm** (about 300 BC): `gcd(a, b) = gcd(b, a mod b)`, because any common divisor of
`a` and `b` also divides `a − q·b`. Stop when `b = 0`; the answer is `a`. Working on absolute values
(`unsigned_abs`, returning `u64` so that `|i64::MIN| = 2⁶³` fits) avoids negative remainders.

**LCM** from the identity `gcd · lcm = |a · b|`: `lcm = |a| / gcd(a, b) · |b|`, dividing first so
the intermediate value never exceeds the answer. The result is a `u128`: the lcm of two `i64`
values can need 126 bits.

## Complexity

| | |
|---|---|
| Time | O(log min(\|a\|, \|b\|)) (the remainder at least halves every two steps; consecutive Fibonacci numbers are the worst case) |
| Extra space | O(1) |

## When to use it

Reducing fractions, aligning periodic events (two timers fire together every `lcm` ticks), the
extended version for [modular inverses](../modularinverse/README.md), and checking coprimality
(`gcd = 1`) for RSA keys and hash table step sizes.

## Usage

```rust
use dsa::algorithms::math::gcdlcm::{gcd, lcm};

assert_eq!(gcd(-12, 18), 6);
assert_eq!(lcm(123_456, 789_012), 8_117_355_456);
assert_eq!((gcd(0, 0), lcm(0, 0)), (0, 0));
```

## Common mistakes

* A negative gcd from `%` on negative operands.
* `a * b / gcd` overflowing (in 32-bit arithmetic `123456 * 789012` already overflows).
* Dividing by `gcd(0, 0) = 0` in `lcm(0, 0)`.
* Recursion depth: fine here (logarithmic), but the loop version needs no stack at all.

## Related lessons

[modularinverse](../modularinverse/README.md), [sieve](../sieve/README.md),
[fastpower](../fastpower/README.md).
