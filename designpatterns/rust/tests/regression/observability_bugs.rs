//! Named regression tests for the observability lessons (distributed tracing,
//! log aggregation, correlation id). Each test name says which bug it guards
//! against.
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::collections::BTreeMap;
use std::rc::Rc;

use designpatterns::microservices::correlationid::{
    self as cid, CorrelationMiddleware, Request, Response,
};
use designpatterns::microservices::distributedtracing::{
    parse_traceparent, SequentialIdGenerator, SpanCollector, Tracer, TRACEPARENT_HEADER,
};
use designpatterns::microservices::logaggregation::{Aggregator, LogQuery};

fn test_tracer() -> Tracer {
    Tracer::new(
        "s",
        Rc::new(|| 0),
        Rc::new(SequentialIdGenerator::new()),
        Rc::new(SpanCollector::new()),
    )
}

/// Bug: accepting an all-zero trace id glued unrelated requests into one
/// giant trace.
#[test]
fn regression_all_zero_trace_id_starts_a_new_trace() {
    let header = format!("00-{}-00f067aa0ba902b7-01", "0".repeat(32));
    assert_eq!(parse_traceparent(&header), None);
    let headers = BTreeMap::from([(TRACEPARENT_HEADER.to_string(), header)]);
    let span = test_tracer().start_span_from_headers("x", &headers);
    assert_eq!(span.parent_id(), None);
    assert_ne!(span.trace_id(), "0".repeat(32));
}

/// Bug: drawing a fresh trace id for every span split one request into many
/// traces.
#[test]
fn regression_child_span_keeps_the_parent_trace_id() {
    let tracer = test_tracer();
    let root = tracer.start_span("root", None);
    let child = tracer.start_span("a", Some(root.context()));
    let grandchild = tracer.start_span("b", Some(child.context()));
    assert_eq!(grandchild.trace_id(), root.trace_id());
    assert_eq!(grandchild.parent_id(), Some(child.span_id()));
}

/// Bug: a parser that stops after the first JSON value accepted a line with
/// garbage (or a second object) after the object.
#[test]
fn regression_json_line_with_trailing_garbage_is_dropped() {
    let agg = Aggregator::new();
    agg.ingest("orders", r#"{"ts":1,"level":"INFO","msg":"x"} garbage"#);
    agg.ingest("orders", r#"{"ts":1,"level":"INFO","msg":"x"}{"ts":2}"#);
    assert_eq!(agg.dropped_count(), 2);
    assert!(agg.records().is_empty());
}

/// Bug: an unstable sort reordered lines that share a millisecond.
#[test]
fn regression_equal_timestamps_keep_arrival_order() {
    let agg = Aggregator::new();
    let want: Vec<String> = (1..=40).map(|i| format!("m{i}")).collect();
    for msg in &want {
        agg.ingest(&format!("svc-{msg}"), &format!("ts=5 level=INFO msg={msg}"));
    }
    let got: Vec<String> = agg
        .query(&LogQuery::new())
        .unwrap()
        .into_iter()
        .map(|r| r.message)
        .collect();
    assert_eq!(got, want);
}

/// Bug: one malformed line stopped the pipeline instead of being counted.
#[test]
fn regression_unparseable_line_is_counted_not_fatal() {
    let agg = Aggregator::new();
    assert!(!agg.ingest("orders", r#"{"ts":1,"level":"INFO","msg":"x""#));
    assert!(agg.ingest("orders", "ts=2 level=INFO msg=y"));
    assert_eq!(agg.dropped_count(), 1);
    assert_eq!(agg.records().len(), 1);
}

/// Bug: echoing the raw header let a client inject CR/LF and forge response
/// headers and log lines.
#[test]
fn regression_invalid_correlation_id_is_replaced_not_echoed() {
    let lines = Rc::new(RefCell::new(Vec::<String>::new()));
    let sink: cid::Sink = {
        let lines = lines.clone();
        Rc::new(move |_: &str, line: &str| lines.borrow_mut().push(line.to_string()))
    };
    let handler = CorrelationMiddleware::new(
        "gw",
        cid::sequential_ids("gw-"),
        Rc::new(|| 0),
        sink,
        cid::LogFormat::Kv,
    )
    .wrap(|_, _| Response::new(200, ""));
    let response = handler(
        &Request::new("GET", "/").with_header(cid::CORRELATION_HEADER, "x\r\nSet-Cookie: admin=1"),
    );
    assert_eq!(response.header(cid::CORRELATION_HEADER), Some("gw-1"));
    assert_eq!(lines.borrow().len(), 1);
    assert!(lines.borrow().iter().all(|l| !l.contains("Set-Cookie")));
}

/// Bug: the downstream service generated its own id because the caller forgot
/// the header.
#[test]
fn regression_downstream_request_carries_the_same_id() {
    let seen = Rc::new(RefCell::new(Vec::<String>::new()));
    let none: cid::Sink = Rc::new(|_: &str, _: &str| {});
    let clock: cid::Clock = Rc::new(|| 0);
    let pay = {
        let seen = seen.clone();
        CorrelationMiddleware::new(
            "pay",
            cid::sequential_ids("pay-"),
            clock.clone(),
            none.clone(),
            cid::LogFormat::Kv,
        )
        .wrap(move |_, ctx| {
            seen.borrow_mut().push(ctx.correlation_id().to_string());
            Response::new(200, "")
        })
    };
    let orders = CorrelationMiddleware::new(
        "orders",
        cid::sequential_ids("ord-"),
        clock,
        none,
        cid::LogFormat::Kv,
    )
    .wrap(move |_, ctx| ctx.call(&pay, &Request::new("POST", "/pay")));
    orders(&Request::new("GET", "/").with_header(cid::CORRELATION_HEADER, "abc"));
    assert_eq!(*seen.borrow(), vec!["abc".to_string()]);
}

/// Bug: only `\n` was escaped, so a bare CR, a terminal escape or U+2028
/// reached the log as it was and forged or garbled a key=value line.
#[test]
fn regression_control_characters_cannot_forge_a_key_value_line() {
    let lines = Rc::new(RefCell::new(Vec::<String>::new()));
    let sink: cid::Sink = {
        let lines = Rc::clone(&lines);
        Rc::new(move |_: &str, line: &str| lines.borrow_mut().push(line.to_string()))
    };
    let handler = CorrelationMiddleware::new(
        "gw",
        cid::sequential_ids("gw-"),
        Rc::new(|| 0),
        sink,
        cid::LogFormat::Kv,
    )
    .wrap(|_, ctx| {
        let fields = BTreeMap::from([
            ("agent".to_string(), "\u{1b}[2K\u{2028}\t".to_string()),
            ("path".to_string(), "/a\r\n\"\\".to_string()),
        ]);
        ctx.log("INFO", "ok\rts=1", &fields).unwrap();
        Response::new(200, "")
    });
    handler(&Request::new("GET", "/"));
    assert_eq!(
        *lines.borrow(),
        [concat!(
            r#"ts=0 level=INFO msg="ok\rts=1" agent="\u001b[2K\u2028"#,
            "\t",
            r#"" correlation_id=gw-1 path="/a\r\n\"\\""#
        )]
    );
}
