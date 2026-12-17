# Sieve of Eratosthenes (Rust)

`sieve` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `math_sieve`.

```bash
cd dsa/rust
cargo run --example math_sieve    # or: make run EXAMPLE=math_sieve
```

## What it is

All primes `<= n`, in ascending order, by crossing out multiples instead of testing each number.
`n < 2`, including negative `n`, gives `[]` without allocating anything.

## How it works

1. `is_prime[0..=n]` starts true, except for 0 and 1.
2. For each `p` with `p · p <= n` that is still marked prime, cross out `p·p, p·p + p, …, <= n`.
   Starting at `p·p` is enough: a smaller multiple `k·p` (`k < p`) was already crossed out by a
   prime factor of `k`. For the same reason no `p > √n` needs to cross anything out.
3. Every index still marked is prime.

## Complexity

| | |
|---|---|
| Time | O(n log log n) (Σ n/p over primes p ≤ √n) |
| Extra space | O(n) (one `bool` per number; a bitset would use n/8 bytes) |

## When to use it

Many primality questions about numbers up to a few hundred million: prime tables, factorisation
by smallest prime factor (store the crossing prime instead of `false`), counting primes, number
theory exercises. For a single large number use a primality test (Miller-Rabin); for ranges far
from 0 use a segmented sieve.

## Usage

```rust
use dsa::algorithms::math::sieve::sieve;

assert_eq!(sieve(30), vec![2, 3, 5, 7, 11, 13, 17, 19, 23, 29]);
assert_eq!(sieve(97).last(), Some(&97));
assert!(sieve(-5).is_empty());
```

## Common mistakes

* A `< n` bound that drops `n` itself when it is prime (the `97` case).
* Allocating `n + 1` entries for a negative `n` (wraps to a huge size or panics).
* Starting the crossing at `2p` (correct but slower) or looping `p` up to `n` instead of `√n`.
* Computing `p * p` in a type that can overflow near the top of the range.

## Related lessons

[gcdlcm](../gcdlcm/README.md), [modularinverse](../modularinverse/README.md).
