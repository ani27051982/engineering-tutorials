//! Runnable demo of the Sidecar lesson: auth headers, request ids, retries and
//! metrics live in a helper next to the app, not in the app's own code.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_sidecar
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use std::cell::Cell;
use std::rc::Rc;

use designpatterns::microservices::apigateway::{Request, Response};
use designpatterns::microservices::sidecar::{Sidecar, SidecarConfig, AUTHORIZATION_HEADER};

/// Sends requests through a sidecar whose app fails every other call, shows
/// the injected token and request id, retries on GET only, reconfiguration,
/// the metrics and the log.
fn main() {
    println!("== Sidecar ==");

    // The app knows nothing about auth, ids or retries; it just answers.
    let calls = Rc::new(Cell::new(0));
    let counter = Rc::clone(&calls);
    let app = move |r: &Request| {
        counter.set(counter.get() + 1);
        // Every second call fails, to give the sidecar something to retry.
        if matches!(counter.get(), 2 | 4 | 6) {
            Response::new(503, "busy")
        } else {
            Response::new(
                200,
                &format!(
                    "{} {} with {:?}",
                    r.method,
                    r.path,
                    r.header(AUTHORIZATION_HEADER)
                ),
            )
        }
    };
    // A deterministic id generator instead of random UUIDs.
    let mut n = 0;
    let mut sidecar =
        Sidecar::with_id_generator(app, SidecarConfig::new("s3cret", true), move || {
            n += 1;
            format!("id-{n}")
        });

    let show = |label: &str, res: &Response, app_calls: u32| {
        println!(
            "{label} -> {} {:?} (x-request-id {:?}, app calls so far {app_calls})",
            res.status,
            res.body,
            res.header("x-request-id")
        )
    };
    let res = sidecar.handle(&Request::new("GET", "/orders"));
    show("GET /orders", &res, calls.get());
    // The app's 2nd call fails with 503; GET is idempotent, so the sidecar retries.
    let res = sidecar.handle(&Request::new("GET", "/orders"));
    show("GET /orders (app 503 once)", &res, calls.get());
    // POST is not idempotent: the sidecar must not retry it.
    let res = sidecar.handle(&Request::new("POST", "/orders"));
    show("POST /orders (app 503)", &res, calls.get());

    // Edge case: change the token and turn retries off without touching the app.
    sidecar.reconfigure(SidecarConfig::new("rotated", false));
    let res = sidecar.handle(&Request::new("GET", "/orders"));
    show(
        "reconfigure(rotated, no retry); GET /orders",
        &res,
        calls.get(),
    );
    let res = sidecar.handle(&Request::new("GET", "/orders"));
    show("GET /orders (app 503, no retry now)", &res, calls.get());

    for m in sidecar.metrics() {
        println!(
            "metrics -> {} count {} errors {}",
            m.route, m.count, m.errors
        );
    }
    for line in sidecar.log() {
        println!("log -> {line}");
    }
    println!(
        "config().retry_idempotent -> {}",
        sidecar.config().retry_idempotent
    );
}
