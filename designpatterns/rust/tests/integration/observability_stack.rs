//! Correlation id + trace context + log aggregation across three in-process
//! services.
//!
//! One checkout request goes gateway -> orders -> payments. Every service is
//! wrapped by the correlation middleware, opens a span from the incoming
//! `traceparent` and logs through its request context into one aggregator
//! (the gateway and payments write JSON, orders writes key=value). The logs
//! are then queried by correlation id and by trace id, and the rebuilt trace
//! tree must match the call graph.
//!
//! Author: Animesh Kumar Dubey

use std::cell::Cell;
use std::collections::BTreeMap;
use std::rc::Rc;

use designpatterns::microservices::correlationid::{
    self as cid, CorrelationMiddleware, Handler, LogFormat, Request, Response,
};
use designpatterns::microservices::distributedtracing::{
    build_trace, inject, SequentialIdGenerator, SpanCollector, SpanContext, SpanStatus, TraceTree,
    Tracer,
};
use designpatterns::microservices::logaggregation::{Aggregator, LogLevel, LogQuery};

/// Three wrapped services sharing one clock, one collector and one aggregator.
struct Shop {
    collector: Rc<SpanCollector>,
    logs: Rc<Aggregator>,
    gateway: Handler,
}

fn fields(pairs: &[(&str, &str)]) -> BTreeMap<String, String> {
    pairs
        .iter()
        .map(|(k, v)| (k.to_string(), v.to_string()))
        .collect()
}

/// A request whose headers carry `ctx` as `traceparent`.
fn traced_request(method: &str, path: &str, ctx: &SpanContext) -> Request {
    let mut request = Request::new(method, path);
    inject(ctx, &mut request.headers);
    request
}

fn shop(payment_declined: bool) -> Shop {
    let now = Rc::new(Cell::new(1000u64));
    let collector = Rc::new(SpanCollector::new());
    let logs = Rc::new(Aggregator::new());
    let clock: cid::Clock = {
        let now = now.clone();
        Rc::new(move || now.get())
    };
    let ids = Rc::new(SequentialIdGenerator::new());
    let cids = cid::sequential_ids("cid-");
    let sink: cid::Sink = {
        let logs = logs.clone();
        Rc::new(move |service: &str, line: &str| {
            logs.ingest(service, line);
        })
    };
    let tracer =
        |service: &str| Tracer::new(service, clock.clone(), ids.clone(), collector.clone());
    let middleware = |service: &str, format: LogFormat| {
        CorrelationMiddleware::new(service, cids.clone(), clock.clone(), sink.clone(), format)
    };

    let payments = {
        let (tracer, now) = (tracer("payments"), now.clone());
        middleware("payments", LogFormat::Json).wrap(move |req, ctx| {
            let mut span = tracer.start_span_from_headers("POST /payments", &req.headers);
            now.set(now.get() + 30);
            let response = if payment_declined {
                span.set_status(SpanStatus::Error).unwrap();
                ctx.log(
                    "ERROR",
                    "card declined",
                    &fields(&[("trace_id", span.trace_id())]),
                )
                .unwrap();
                Response::new(402, "declined")
            } else {
                span.set_status(SpanStatus::Ok).unwrap();
                let f = fields(&[("trace_id", span.trace_id()), ("amount_cents", "1999")]);
                ctx.log("INFO", "payment captured", &f).unwrap();
                Response::new(200, "paid")
            };
            span.end().unwrap(); // one end() after the branches covers both paths
            response
        })
    };

    let orders = {
        let (tracer, now) = (tracer("orders"), now.clone());
        middleware("orders", LogFormat::Kv).wrap(move |req, ctx| {
            let mut span = tracer.start_span_from_headers("POST /orders", &req.headers);
            now.set(now.get() + 5);
            let f = fields(&[("trace_id", span.trace_id()), ("order_id", "42")]);
            ctx.log("INFO", "creating order", &f).unwrap();
            let paid = ctx.call(
                &payments,
                &traced_request("POST", "/payments", span.context()),
            );
            now.set(now.get() + 2);
            let response = if paid.status == 200 {
                Response::new(201, "")
            } else {
                ctx.log("WARN", "order cancelled", &f).unwrap();
                Response::new(409, "")
            };
            span.end().unwrap();
            response
        })
    };

    let gateway = {
        let (tracer, now) = (tracer("gateway"), now.clone());
        middleware("gateway", LogFormat::Json).wrap(move |req, ctx| {
            let mut span = tracer.start_span_from_headers("GET /checkout", &req.headers);
            let f = fields(&[("trace_id", span.trace_id()), ("path", req.path.as_str())]);
            ctx.log("INFO", "request received", &f).unwrap();
            now.set(now.get() + 1);
            let resp = ctx.call(&orders, &traced_request("POST", "/orders", span.context()));
            now.set(now.get() + 1);
            let status = resp.status.to_string();
            let f = fields(&[("trace_id", span.trace_id()), ("status", status.as_str())]);
            ctx.log("INFO", "request completed", &f).unwrap();
            span.end().unwrap();
            Response::new(resp.status, "")
        })
    };
    Shop {
        collector,
        logs,
        gateway,
    }
}

impl Shop {
    fn query(&self, q: &LogQuery) -> Vec<String> {
        self.logs
            .query(q)
            .unwrap()
            .iter()
            .map(|r| {
                format!(
                    "{} {} {} {}",
                    r.timestamp_ms,
                    r.service,
                    r.level.as_str(),
                    r.message
                )
            })
            .collect()
    }

    fn tree(&self, trace_id: &str) -> TraceTree {
        build_trace(&self.collector.trace(trace_id)).unwrap()
    }
}

#[test]
fn one_id_and_one_trace_follow_the_request_through_three_services() {
    let s = shop(false);
    let response = (s.gateway)(&Request::new("GET", "/checkout"));
    assert_eq!(response.status, 201);
    // Generated once at the edge, reused downstream.
    assert_eq!(response.header(cid::CORRELATION_HEADER), Some("cid-1"));

    let by_id = s.query(&LogQuery::new().field("correlation_id", "cid-1"));
    assert_eq!(
        by_id,
        vec![
            "1000 gateway INFO request received",
            "1006 orders INFO creating order",
            "1036 payments INFO payment captured",
            "1039 gateway INFO request completed",
        ]
    );
    assert_eq!(s.logs.dropped_count(), 0);

    // The logs carry the trace id too, so logs and traces can be joined.
    let trace_ids = s.collector.trace_ids();
    assert_eq!(trace_ids.len(), 1);
    assert_eq!(
        s.query(&LogQuery::new().field("trace_id", &trace_ids[0])),
        by_id
    );

    let tree = s.tree(&trace_ids[0]);
    assert_eq!(
        tree.render(),
        vec![
            "gateway:GET /checkout 39ms",
            "  orders:POST /orders 37ms",
            "    payments:POST /payments 30ms",
        ]
    );
    let services: Vec<&str> = tree
        .critical_path()
        .iter()
        .map(|n| n.span.service.as_str())
        .collect();
    assert_eq!(services, vec!["gateway", "orders", "payments"]);
}

#[test]
fn client_supplied_ids_are_continued_and_requests_stay_separate() {
    let s = shop(false);
    let client_trace = "4bf92f3577b34da6a3ce929d0e0e4736";
    (s.gateway)(
        &Request::new("GET", "/checkout")
            .with_header("x-correlation-id", "client-7")
            .with_header(
                "traceparent",
                &format!("00-{client_trace}-00f067aa0ba902b7-01"),
            ),
    );
    (s.gateway)(&Request::new("GET", "/checkout"));

    assert_eq!(
        s.collector.trace_ids(),
        vec![client_trace.to_string(), format!("{}1", "0".repeat(31))]
    );
    // The root's parent is the client's span, which was not collected here.
    assert_eq!(
        s.tree(client_trace).roots()[0].span.parent_id.as_deref(),
        Some("00f067aa0ba902b7")
    );
    for id in ["client-7", "cid-1"] {
        let lines = s.query(&LogQuery::new().field("correlation_id", id));
        assert_eq!(lines.len(), 4, "{id}");
    }
}

#[test]
fn a_declined_payment_is_found_by_level_and_marked_in_the_trace() {
    let s = shop(true);
    let response = (s.gateway)(
        &Request::new("GET", "/checkout")
            .with_header(cid::CORRELATION_HEADER, "bad id with spaces"),
    );
    assert_eq!(response.status, 409);
    let id = response.header(cid::CORRELATION_HEADER).unwrap();

    let by_id = LogQuery::new().field("correlation_id", id);
    assert_eq!(
        s.query(&by_id.clone().min_level("WARN")),
        vec![
            "1000 gateway WARN invalid correlation id replaced",
            "1036 payments ERROR card declined",
            "1038 orders WARN order cancelled",
        ]
    );
    let counts = s.logs.count_by_level(&by_id).unwrap();
    assert_eq!((counts[&LogLevel::Error], counts[&LogLevel::Warn]), (1, 2));

    let lines = s.tree(&s.collector.trace_ids()[0]).render();
    assert_eq!(
        lines.last().map(String::as_str),
        Some("    payments:POST /payments 30ms ERROR")
    );
}
