//! Runnable demo of the Correlation ID lesson: middleware gives each request
//! an id (or keeps the caller's), puts it on every log line and passes it on.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_correlationid
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::collections::BTreeMap;
use std::rc::Rc;

use designpatterns::microservices::correlationid::{
    is_valid_correlation_id, sequential_ids, Clock, CorrelationMiddleware, LogFormat, Request,
    Response, Sink, CORRELATION_HEADER,
};

/// Sends requests through gateway -> payments: one with no id, one with a
/// valid caller id, one with an invalid id; prints every log line and the
/// error for an unknown log level.
fn main() {
    println!("== Correlation ID ==");

    let lines = Rc::new(RefCell::new(Vec::new()));
    let sink: Sink = {
        let lines = Rc::clone(&lines);
        Rc::new(move |service: &str, line: &str| {
            lines.borrow_mut().push(format!("{service} | {line}"))
        })
    };
    let clock: Clock = Rc::new(|| 1_000);

    let payments = CorrelationMiddleware::new(
        "payments",
        sequential_ids("pay-"),
        clock.clone(),
        sink.clone(),
        LogFormat::Kv,
    )
    .wrap(|_req, ctx| {
        let _ = ctx.log("INFO", "payment captured", &BTreeMap::new());
        Response::new(200, "paid")
    });
    let gateway_mw = CorrelationMiddleware::new(
        "gateway",
        sequential_ids("gw-"),
        clock,
        sink,
        LogFormat::Json,
    );
    let gateway = gateway_mw.wrap(move |_req, ctx| {
        let _ = ctx.log("INFO", "request received", &BTreeMap::new());
        // ctx.call copies the id onto the outgoing request: no manual plumbing.
        ctx.call(&payments, &Request::new("POST", "/payments"))
    });

    let requests = [
        ("no id", Request::new("GET", "/checkout")),
        (
            "caller id",
            Request::new("GET", "/checkout").with_header(CORRELATION_HEADER, "mobile-7f3a"),
        ),
        // An id with spaces/newlines could forge log lines, so it is replaced.
        (
            "invalid id",
            Request::new("GET", "/checkout").with_header(CORRELATION_HEADER, "bad id\nlevel=ERROR"),
        ),
    ];
    for (label, req) in requests {
        let res = gateway(&req);
        println!(
            "gateway({label}) -> {} {:?}, response {CORRELATION_HEADER} {:?}",
            res.status,
            res.body,
            res.header(CORRELATION_HEADER)
        );
    }
    for line in lines.borrow().iter() {
        println!("  log: {line}");
    }

    // resolve_id keeps a valid incoming id; the flag is true only when a
    // header was present but invalid (and so replaced).
    let with_id = Request::new("GET", "/").with_header(CORRELATION_HEADER, "web-1");
    println!(
        "resolve_id(header web-1) -> {:?}",
        gateway_mw.resolve_id(&with_id)
    );
    println!(
        "is_valid_correlation_id(\"abc-123\") -> {}",
        is_valid_correlation_id("abc-123")
    );
    println!(
        "is_valid_correlation_id(\"\") -> {}",
        is_valid_correlation_id("")
    );

    // Error path: an unknown log level is rejected instead of written.
    let strict = CorrelationMiddleware::new(
        "audit",
        sequential_ids("a-"),
        Rc::new(|| 0),
        Rc::new(|_: &str, _: &str| {}),
        LogFormat::Kv,
    )
    .wrap(|_req, ctx| match ctx.log("LOUD", "x", &BTreeMap::new()) {
        Ok(()) => Response::new(200, "logged"),
        Err(e) => Response::new(500, &format!("error: {e}")),
    });
    let res = strict(&Request::new("GET", "/"));
    println!("ctx.log(\"LOUD\") -> {} {:?}", res.status, res.body);
}
