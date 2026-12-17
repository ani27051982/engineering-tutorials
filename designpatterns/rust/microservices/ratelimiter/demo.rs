//! Runnable demo of the Rate Limiter lesson: a token bucket per API key, with
//! per-key overrides, driven by an injected clock.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_ratelimiter
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::microservices::ratelimiter::{ManualClock, RateLimiter};

/// Drains a 2-token bucket, shows the Retry-After hint, refills by advancing
/// the clock, gives a partner key a bigger bucket, and shows the errors.
fn main() {
    println!("== Rate Limiter (token bucket) ==");

    let clock = ManualClock::new(0);
    // Capacity 2, refill 1 token per second.
    let mut limiter = match RateLimiter::new(2, 1, clock.clone()) {
        Ok(l) => l,
        Err(e) => {
            println!("RateLimiter::new -> error: {e}");
            return;
        }
    };

    let ask = |limiter: &mut RateLimiter<ManualClock>, label: &str, key: &str| match limiter
        .try_acquire(key)
    {
        Ok(d) => println!(
            "{label}: try_acquire({key}) -> allowed {}, remaining {}, retry_after_ms {}",
            d.allowed, d.remaining, d.retry_after_ms
        ),
        Err(e) => println!("{label}: try_acquire({key:?}) -> error: {e}"),
    };

    for _ in 0..3 {
        ask(&mut limiter, "t=0", "free-key");
    }
    // Each key has its own bucket.
    ask(&mut limiter, "t=0", "other-key");

    clock.advance(500);
    ask(&mut limiter, "t=500", "free-key");
    clock.advance(500);
    ask(&mut limiter, "t=1000", "free-key");

    // A long idle period refills only up to capacity, never beyond.
    clock.advance(60_000);
    for _ in 0..3 {
        ask(&mut limiter, "t=61000", "free-key");
    }

    let _ = limiter.set_override("partner-key", 100, 50);
    println!(
        "set_override(partner-key, 100, 50); limits_for -> {:?}",
        limiter.limits_for("partner-key")
    );
    ask(&mut limiter, "t=61000", "partner-key");

    // Error paths.
    ask(&mut limiter, "t=61000", "");
    match RateLimiter::new(0, 1, clock.clone()) {
        Ok(_) => println!("RateLimiter::new(capacity 0) -> unexpected ok"),
        Err(e) => println!("RateLimiter::new(capacity 0) -> error: {e}"),
    }
}
