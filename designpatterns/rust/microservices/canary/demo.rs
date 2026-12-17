//! Runnable demo of the Canary lesson: users are split by a stable hash of
//! their id; the canary's share grows by stages and rolls back on errors.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_canary
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::microservices::apigateway::{Request, Response};
use designpatterns::microservices::canary::{
    fnv1a32, stable_bucket, CanaryRelease, CANARY, CANARY_STAGES,
};

/// Counts how many of 1000 fixed user ids the release sends to the canary.
fn canary_users(release: &CanaryRelease) -> usize {
    (0..1000)
        .filter(|i| release.route(&format!("user-{i}")) == CANARY)
        .count()
}

/// Promotes a healthy canary through every stage, then shows a bad canary
/// rolling itself back, and the errors for bad config and a finished release.
fn main() {
    println!("== Canary release ==");

    // The hash is fixed (FNV-1a), so the same user always lands in the same bucket.
    println!(
        "fnv1a32(\"user-1\") -> {}, stable_bucket(\"user-1\") -> {}",
        fnv1a32("user-1"),
        stable_bucket("user-1")
    );
    println!("CANARY_STAGES -> {CANARY_STAGES:?}");

    let good = CanaryRelease::new(
        |_: &Request| Response::new(200, "v1"),
        |_: &Request| Response::new(200, "v2"),
        100, // roll back above 100 per mille (10 %) errors
        5,   // but only after 5 canary requests in the stage
    );
    let mut release = match good {
        Ok(r) => r,
        Err(e) => {
            println!("CanaryRelease::new -> error: {e}");
            return;
        }
    };
    println!(
        "new -> state {}, percent {}, canary users of 1000: {}",
        release.state(),
        release.percent(),
        canary_users(&release)
    );
    while let Ok(p) = release.promote() {
        println!(
            "promote() -> {p} %, canary users of 1000: {}",
            canary_users(&release)
        );
    }
    println!("state -> {}", release.state());
    // Error path: a completed release can't be promoted further.
    println!(
        "promote() after 100 % -> {:?}",
        release.promote().map_err(|e| e.to_string())
    );

    // A canary that fails every request.
    let mut bad = match CanaryRelease::new(
        |_: &Request| Response::new(200, "v1"),
        |_: &Request| Response::new(500, "v2 crashed"),
        100,
        3,
    ) {
        Ok(r) => r,
        Err(e) => {
            println!("CanaryRelease::new -> error: {e}");
            return;
        }
    };
    let _ = bad.promote();
    let _ = bad.promote(); // 5 %
    let canary_user = (0..1000)
        .map(|i| format!("user-{i}"))
        .find(|u| bad.route(u) == CANARY);
    if let Some(user) = canary_user {
        for n in 1..=3 {
            let res = bad.serve(&user, &Request::new("GET", "/"));
            println!(
                "bad canary at 5 %: serve({user}) #{n} -> {} {:?}; state {}, percent {}",
                res.status,
                res.body,
                bad.state(),
                bad.percent()
            );
        }
        // After the automatic rollback the same user is back on stable.
        let res = bad.serve(&user, &Request::new("GET", "/"));
        println!(
            "after rollback: serve({user}) -> {} {:?}",
            res.status, res.body
        );
    }
    println!("metrics(canary) -> {:?}", bad.metrics(CANARY));
    println!(
        "metrics(\"v3\") -> {:?}",
        bad.metrics("v3").map_err(|e| e.to_string())
    );

    match CanaryRelease::new(
        |_: &Request| Response::new(200, ""),
        |_: &Request| Response::new(200, ""),
        2000,
        1,
    ) {
        Ok(_) => println!("CanaryRelease::new(threshold 2000) -> unexpected ok"),
        Err(e) => println!("CanaryRelease::new(threshold 2000 per mille) -> error: {e}"),
    }
}
