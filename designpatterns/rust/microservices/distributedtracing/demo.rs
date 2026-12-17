//! Runnable demo of the Distributed Tracing lesson: spans in three services
//! share one trace id, passed in a W3C `traceparent` header, and form a tree.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_distributedtracing
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use std::cell::Cell;
use std::collections::BTreeMap;
use std::rc::Rc;

use designpatterns::microservices::distributedtracing::{
    build_trace, extract, format_traceparent, inject, parse_traceparent, Clock, IdGenerator,
    SequentialIdGenerator, SpanCollector, SpanStatus, Tracer, TRACEPARENT_HEADER,
};

/// Traces gateway -> orders -> payments with a manual clock and sequential
/// ids, renders the tree and its critical path, and shows header parsing and
/// the errors for a reused span and an empty trace.
fn main() {
    println!("== Distributed Tracing ==");

    // Injected time and ids keep the output identical on every run.
    let now = Rc::new(Cell::new(0u64));
    let clock: Clock = {
        let now = Rc::clone(&now);
        Rc::new(move || now.get())
    };
    let collector = Rc::new(SpanCollector::new());
    let ids: Rc<dyn IdGenerator> = Rc::new(SequentialIdGenerator::new());
    let gateway = Tracer::new("gateway", clock.clone(), ids.clone(), collector.clone());
    let orders = Tracer::new("orders", clock.clone(), ids.clone(), collector.clone());
    let payments = Tracer::new("payments", clock, ids, collector.clone());

    let mut root = gateway.start_span("GET /checkout", None);
    let mut headers = BTreeMap::new();
    // Propagation: the context travels as a header on the outgoing call.
    inject(root.context(), &mut headers);
    println!(
        "inject -> {TRACEPARENT_HEADER}: {}",
        headers[TRACEPARENT_HEADER]
    );

    let mut order_span = orders.start_span_from_headers("POST /orders", &headers);
    let _ = order_span.set_attribute("order.id", "42");
    now.set(5);
    // A child span inside the same service passes its parent's context directly.
    let mut db = orders.start_span("INSERT orders", Some(order_span.context()));
    now.set(12);
    let _ = db.end();

    let mut pay_headers = BTreeMap::new();
    inject(order_span.context(), &mut pay_headers);
    let mut pay_span = payments.start_span_from_headers("POST /charge", &pay_headers);
    now.set(40);
    let _ = pay_span.set_status(SpanStatus::Error);
    let _ = pay_span.set_attribute("error", "card declined");
    let _ = pay_span.end();
    now.set(42);
    let _ = order_span.end();
    now.set(45);
    let _ = root.end();

    println!("trace_ids() -> {:?}", collector.trace_ids());
    match build_trace(&collector.trace(root.trace_id())) {
        Ok(tree) => {
            for line in tree.render() {
                println!("  {line}");
            }
            let path: Vec<String> = tree
                .critical_path()
                .iter()
                .map(|n| format!("{}:{} {}ms", n.span.service, n.span.name, n.duration_ms()))
                .collect();
            println!("critical_path() -> {path:?}");
        }
        Err(e) => println!("build_trace -> error: {e}"),
    }
    for s in collector
        .spans()
        .iter()
        .filter(|s| s.status == SpanStatus::Error)
    {
        println!("error span -> {}:{} {:?}", s.service, s.name, s.attributes);
    }

    // Header round trip, and what happens with a malformed header.
    let text = format_traceparent(root.context());
    println!("format_traceparent(root) -> {text}");
    println!(
        "parse_traceparent(..) == root context -> {}",
        parse_traceparent(&text).as_ref() == Some(root.context())
    );
    println!(
        "parse_traceparent(\"garbage\") -> {:?}",
        parse_traceparent("garbage")
    );
    let bad = BTreeMap::from([(TRACEPARENT_HEADER.to_string(), "00-xyz".to_string())]);
    println!("extract(bad header) -> {:?}", extract(&bad));
    // Edge case: a request with no/invalid header starts a new trace.
    let fresh = gateway.start_span_from_headers("GET /health", &bad);
    println!(
        "start_span_from_headers(bad header) -> new trace {} (parent {:?})",
        fresh.trace_id(),
        fresh.parent_id()
    );

    // Error paths.
    println!(
        "root.end() again -> {:?}",
        root.end().map(|_| ()).map_err(|e| e.to_string())
    );
    println!(
        "build_trace(&[]) -> {:?}",
        build_trace(&[]).map(|_| ()).map_err(|e| e.to_string())
    );
    println!(
        "SpanStatus::parse(\"FINE\") -> {:?}",
        SpanStatus::parse("FINE").map_err(|e| e.to_string())
    );
}
