//! Runnable demo of the Retry lesson: `RetryPolicy` retries a failing call
//! with capped exponential backoff, sleeping through an injected `Sleeper`.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_retry
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::microservices::retry::{RecordingSleeper, RetryPolicy};

/// Shows the delay schedule, a call that succeeds on the third attempt, one
/// that never succeeds, a non-retryable error, jitter, and a bad config.
fn main() {
    println!("== Retry (RetryPolicy) ==");

    // 4 attempts, 100 ms base, x2 each time, capped at 300 ms.
    let policy = match RetryPolicy::new(4, 100, 2, 300) {
        Ok(p) => p,
        Err(e) => {
            println!("RetryPolicy::new -> error: {e}");
            return;
        }
    };
    let delays: Vec<u64> = (0..4).map(|i| policy.delay_for(i)).collect();
    println!("RetryPolicy::new(4, 100, 2, 300).delay_for(0..4) -> {delays:?}");

    // The RecordingSleeper records instead of sleeping, so this runs instantly.
    let mut sleeper = RecordingSleeper::new();
    let result = policy.execute(&mut sleeper, |attempt| {
        if attempt < 3 {
            Err(format!("timeout on attempt {attempt}"))
        } else {
            Ok(format!("price 4999 on attempt {attempt}"))
        }
    });
    println!(
        "execute(fails twice) -> {result:?}, slept {:?}",
        sleeper.delays
    );

    let mut sleeper = RecordingSleeper::new();
    let result: Result<(), _> =
        policy.execute(&mut sleeper, |attempt| Err(format!("down #{attempt}")));
    match result {
        Ok(()) => println!("execute(always fails) -> unexpected ok"),
        Err(e) => println!(
            "execute(always fails) -> error: {e} (attempts {}, slept {:?})",
            e.attempts, sleeper.delays
        ),
    }

    // Only transient errors are worth retrying; a 400 fails immediately.
    let mut sleeper = RecordingSleeper::new();
    let result: Result<(), _> =
        policy.execute_if(&mut sleeper, |status: &u16| *status >= 500, |_| Err(400u16));
    println!(
        "execute_if(non-retryable 400) -> {:?}, slept {:?}",
        result.map_err(|e| (e.attempts, e.last_error)),
        sleeper.delays
    );

    // Jitter is injected too, so the "randomness" is reproducible here.
    if let Ok(jittered) = RetryPolicy::new(3, 100, 2, 1_000) {
        let jittered = jittered.with_jitter(|d| d / 2);
        let mut sleeper = RecordingSleeper::new();
        let _: Result<(), _> = jittered.execute(&mut sleeper, |_| Err("busy"));
        println!(
            "with_jitter(d / 2), 3 attempts -> slept {:?}",
            sleeper.delays
        );
    }

    // Error path: a policy that never tries is a configuration error.
    match RetryPolicy::new(0, 100, 2, 300) {
        Ok(_) => println!("RetryPolicy::new(0 attempts) -> unexpected ok"),
        Err(e) => println!("RetryPolicy::new(0 attempts) -> error: {e}"),
    }
}
