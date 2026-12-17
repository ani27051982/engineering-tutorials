//! Runnable demo of the Circuit Breaker lesson: after enough consecutive
//! failures the breaker opens and fails fast, then probes again after a timeout.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_circuitbreaker
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::microservices::circuitbreaker::{CircuitBreaker, CircuitError, ManualClock};

/// Drives a breaker (threshold 3, reset 1000 ms) through
/// CLOSED -> OPEN -> HALF_OPEN -> OPEN -> HALF_OPEN -> CLOSED with an injected clock.
fn main() {
    println!("== Circuit Breaker ==");

    let clock = ManualClock::new(0);
    let mut breaker = CircuitBreaker::new(3, 1_000, clock.clone());
    let mut backend_calls = 0;

    // A tiny helper so each step prints the outcome and the breaker state.
    let mut call = |breaker: &mut CircuitBreaker<ManualClock>, label: &str, ok: bool| {
        let result = breaker.call(|| {
            backend_calls += 1;
            if ok {
                Ok("stock: 7")
            } else {
                Err("inventory 500")
            }
        });
        let outcome = match result {
            Ok(v) => format!("ok {v:?}"),
            Err(CircuitError::Open) => "error: circuit open (backend not called)".to_string(),
            Err(CircuitError::Inner(e)) => format!("error: {e}"),
        };
        println!(
            "{label} -> {outcome}; state {}, failures {}, backend calls {backend_calls}",
            breaker.state(),
            breaker.consecutive_failures()
        );
    };

    call(&mut breaker, "t=0 call (ok)", true);
    for i in 1..=3 {
        call(
            &mut breaker,
            &format!("t=0 call #{i} (backend fails)"),
            false,
        );
    }
    // Open: calls fail fast without touching the struggling backend.
    call(&mut breaker, "t=0 call while open", true);

    clock.advance(999);
    call(&mut breaker, "t=999 call (1 ms before reset)", true);

    // After the reset timeout one trial call goes through (half-open).
    clock.advance(1);
    call(&mut breaker, "t=1000 trial call fails", false);
    // A failed trial re-opens the breaker and restarts the timer.
    clock.advance(1_000);
    call(&mut breaker, "t=2000 trial call succeeds", true);
    call(&mut breaker, "t=2000 next call", true);
}
