//! Runnable demo of the Timeout lesson: per-call timeouts and a request-wide
//! deadline, on a simulated downstream that moves an injected clock.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_timeout
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::microservices::timeout::{
    Deadline, ManualClock, SimulatedDownstream, TimeLimiter, TimeoutError,
};

/// Calls a fast and a slow downstream through a `TimeLimiter`, then spends a
/// 1000 ms `Deadline` across three calls until it is exhausted.
fn main() {
    println!("== Timeout (TimeLimiter + Deadline) ==");

    let clock = ManualClock::new(0);
    let limiter = TimeLimiter::new(clock.clone());
    let fast = SimulatedDownstream::new(clock.clone(), 200, "price 4999");
    let slow = SimulatedDownstream::new(clock.clone(), 900, "stock 7");

    println!(
        "limiter.call(500, fast 200 ms) -> {:?}",
        limiter.call(500, |t| fast.call(t))
    );
    // The caller stops waiting at 500 ms; the clock only moves by the timeout.
    println!(
        "limiter.call(500, slow 900 ms) -> {:?}",
        limiter.call(500, |t| slow.call(t))
    );
    println!(
        "limiter.call(0, ..) -> {:?}",
        limiter.call(0, |t| fast.call(t))
    );
    println!("clock now -> {} ms", now(&clock));

    // A deadline is one budget for the whole request, shared by every call.
    let start = now(&clock);
    let deadline = Deadline::new(clock.clone(), 1_000);
    let pricing = SimulatedDownstream::new(clock.clone(), 600, "price");
    println!(
        "Deadline(1000).call(pricing 600 ms) -> {:?}, remaining {}",
        deadline.call(|t| pricing.call(t), None),
        deadline.remaining_ms()
    );

    // Each call gets min(remaining, its own timeout).
    let inventory = SimulatedDownstream::new(clock.clone(), 700, "stock");
    println!(
        "call(inventory 700 ms, timeout 300) -> {:?}, remaining {}",
        deadline.call(|t| inventory.call(t), Some(300)),
        deadline.remaining_ms()
    );

    let reviews = SimulatedDownstream::new(clock.clone(), 50, "reviews");
    println!(
        "call(reviews 50 ms) -> {:?}, remaining {}",
        deadline.call(|t| reviews.call(t), None),
        deadline.remaining_ms()
    );
    let more = SimulatedDownstream::new(clock.clone(), 100, "more");
    println!(
        "call(more 100 ms) -> {:?}",
        deadline.call(|t| more.call(t), None)
    );

    // Once expired, calls are refused without running at all.
    clock.advance(100);
    println!("is_expired() -> {}", deadline.is_expired());
    let result = deadline.call(|_| -> Result<&str, TimeoutError> { Ok("never runs") }, None);
    match result {
        Ok(v) => println!("call after expiry -> unexpected {v}"),
        Err(e) => println!("call after expiry -> error: {e}"),
    }
    println!(
        "clock moved {} ms since the deadline started (budget 1000)",
        now(&clock) - start
    );
}

/// Reads the manual clock through the `Clock` trait.
fn now(clock: &ManualClock) -> u64 {
    use designpatterns::microservices::timeout::Clock;
    clock.now_ms()
}
