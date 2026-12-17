//! # Modular inverse demo
//!
//! A runnable tour of `mod_inverse`: the x in 0..m with a·x ≡ 1 (mod m),
//! found with the extended Euclidean algorithm; small examples checked by
//! multiplying back, a negative a, and inputs with no inverse (a and m
//! share a factor) or a modulus below 2, which return errors.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example math_modularinverse
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::math::modularinverse::mod_inverse;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Modular inverse ==");
    for (a, m) in [(3, 11), (10, 17), (7, 26)] {
        match mod_inverse(a, m) {
            // Check the answer the way the definition says: a * x mod m == 1.
            Ok(x) => println!(
                "mod_inverse({a}, {m}) -> {x} (check: {a} * {x} mod {m} = {})",
                a * x % m
            ),
            Err(e) => println!("mod_inverse({a}, {m}) -> error: {e}"),
        }
    }
    println!(
        "mod_inverse(-3, 11) -> {:?} (negative a)",
        mod_inverse(-3, 11)
    );
    // Error paths: gcd(2, 4) = 2, so no x works; and a modulus below 2.
    for (a, m) in [(2, 4), (3, 1)] {
        match mod_inverse(a, m) {
            Ok(x) => println!("mod_inverse({a}, {m}) -> {x}"),
            Err(e) => println!("mod_inverse({a}, {m}) -> error: {e}"),
        }
    }
}
