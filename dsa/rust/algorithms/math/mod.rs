//! # Math
//!
//! Number theory building blocks that other algorithms rely on: hashing
//! (Rabin-Karp), cryptography (RSA), fractions, scheduling.
//!
//! | Module | Function | Time |
//! |---|---|---|
//! | [`gcdlcm`] | `gcd`, `lcm` | O(log min(\|a\|, \|b\|)) |
//! | [`sieve`] | `sieve` | O(n log log n) |
//! | [`fastpower`] | `fast_power` | O(log exp) |
//! | [`modularinverse`] | `mod_inverse` | O(log m) |
//!
//! Author: Animesh Kumar Dubey

pub mod fastpower;
pub mod gcdlcm;
pub mod modularinverse;
pub mod sieve;
