//! An order saga that is traced, correlated and logged.
//!
//! The orders service is wrapped by the correlation middleware and runs the
//! saga lesson's orchestrator. Every step and every compensation gets a child
//! span of the request span and a log line with the correlation id, so a
//! failed saga can be investigated from either side: the aggregated logs or
//! the trace tree.
//!
//! Author: Animesh Kumar Dubey

use std::cell::Cell;
use std::collections::BTreeMap;
use std::rc::Rc;

use designpatterns::microservices::correlationid::{
    self as cid, CorrelationMiddleware, LogFormat, Request, RequestContext, Response,
};
use designpatterns::microservices::distributedtracing::{
    build_trace, SequentialIdGenerator, SpanCollector, SpanContext, SpanStatus, Tracer,
};
use designpatterns::microservices::logaggregation::{Aggregator, LogLevel, LogQuery};
use designpatterns::microservices::saga::{Saga, SagaStatus};

/// Runs `work` inside a child span of `parent` and logs the outcome.
fn traced(
    tracer: &Tracer,
    parent: &SpanContext,
    ctx: &RequestContext,
    now: &Cell<u64>,
    name: &str,
    work: impl FnOnce() -> Result<(), String>,
) -> Result<(), String> {
    let mut span = tracer.start_span(name, Some(parent));
    now.set(now.get() + 10);
    let result = work();
    match &result {
        Ok(()) => ctx.log("INFO", &format!("{name} done"), &BTreeMap::new()),
        Err(reason) => {
            span.set_status(SpanStatus::Error).unwrap();
            let fields = BTreeMap::from([("reason".to_string(), reason.clone())]);
            ctx.log("ERROR", &format!("{name} failed"), &fields)
        }
    }
    .unwrap();
    span.end().unwrap();
    result
}

#[test]
fn failed_saga_shows_compensation_in_logs_and_trace() {
    let now = Rc::new(Cell::new(0u64));
    let clock: cid::Clock = {
        let now = now.clone();
        Rc::new(move || now.get())
    };
    let collector = Rc::new(SpanCollector::new());
    let logs = Rc::new(Aggregator::new());
    let tracer = Tracer::new(
        "orders",
        clock.clone(),
        Rc::new(SequentialIdGenerator::new()),
        collector.clone(),
    );
    let stock = Rc::new(Cell::new(5));

    let sink: cid::Sink = {
        let logs = logs.clone();
        Rc::new(move |service: &str, line: &str| {
            logs.ingest(service, line);
        })
    };
    let service = {
        let (now, stock) = (now.clone(), stock.clone());
        CorrelationMiddleware::new(
            "orders",
            Rc::new(|| "cid-1".to_string()),
            clock,
            sink,
            LogFormat::Kv,
        )
        .wrap(move |req, ctx| {
            let mut root = tracer.start_span_from_headers("place_order", &req.headers);
            let root_ctx = root.context().clone();
            let (t, n) = (&tracer, &*now);
            let outcome = Saga::new()
                .step(
                    "reserve_stock",
                    || {
                        traced(t, &root_ctx, ctx, n, "reserve_stock", || {
                            stock.set(stock.get() - 1);
                            Ok(())
                        })
                    },
                    || {
                        // Compensations cannot fail in this saga lesson.
                        traced(t, &root_ctx, ctx, n, "undo reserve_stock", || {
                            stock.set(stock.get() + 1);
                            Ok(())
                        })
                        .unwrap()
                    },
                )
                .step(
                    "charge_card",
                    || {
                        traced(t, &root_ctx, ctx, n, "charge_card", || {
                            Err("card declined".to_string())
                        })
                    },
                    || {},
                )
                .run();
            let (status, level, code) = match outcome.status {
                SagaStatus::Completed => (SpanStatus::Ok, "INFO", 201),
                SagaStatus::Compensated => (SpanStatus::Error, "WARN", 409),
            };
            root.set_status(status).unwrap();
            let fields = BTreeMap::from([("log".to_string(), outcome.log.join(","))]);
            ctx.log(level, &format!("saga {}", outcome.status), &fields)
                .unwrap();
            root.end().unwrap();
            Response::new(code, "")
        })
    };

    let response = service(
        &Request::new("POST", "/orders").with_header(cid::CORRELATION_HEADER, "order-req-9"),
    );
    assert_eq!(response.status, 409);
    assert_eq!(stock.get(), 5);

    let hits = logs
        .query(&LogQuery::new().field("correlation_id", "order-req-9"))
        .unwrap();
    let messages: Vec<&str> = hits.iter().map(|r| r.message.as_str()).collect();
    assert_eq!(
        messages,
        vec![
            "reserve_stock done",
            "charge_card failed",
            "undo reserve_stock done",
            "saga COMPENSATED"
        ]
    );
    let last = hits.last().unwrap();
    assert_eq!(last.level, LogLevel::Warn);
    assert_eq!(
        last.fields["log"],
        "do:reserve_stock,fail:charge_card,undo:reserve_stock"
    );
    let errors = logs.query(&LogQuery::new().min_level("ERROR")).unwrap();
    assert_eq!(errors.len(), 1);
    assert_eq!(errors[0].fields["reason"], "card declined");

    let tree = build_trace(&collector.trace(&collector.trace_ids()[0])).unwrap();
    assert_eq!(
        tree.render(),
        vec![
            "orders:place_order 30ms ERROR",
            "  orders:reserve_stock 10ms",
            "  orders:charge_card 10ms ERROR",
            "  orders:undo reserve_stock 10ms",
        ]
    );
}
