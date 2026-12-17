//! Runnable demo of the Log Aggregation lesson: services write JSON or
//! key=value lines; one aggregator parses them into records you can query.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_logaggregation
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use std::cell::Cell;
use std::collections::BTreeMap;
use std::rc::Rc;

use designpatterns::microservices::logaggregation::{
    parse_line, Aggregator, Clock, LogFormat, LogLevel, LogQuery, ServiceLogger, Sink,
};

/// Ships lines from two services in two formats, drops an unparseable line,
/// queries by level, field, service and time, counts by level, and shows the
/// query errors.
fn main() {
    println!("== Log Aggregation ==");

    let now = Rc::new(Cell::new(1_000u64));
    let clock: Clock = {
        let now = Rc::clone(&now);
        Rc::new(move || now.get())
    };
    let logs = Rc::new(Aggregator::new());
    // The sink stands in for a log shipper: every line goes to the aggregator.
    let sink: Sink = {
        let logs = Rc::clone(&logs);
        Rc::new(move |service: &str, line: &str| {
            logs.ingest(service, line);
        })
    };
    let orders = ServiceLogger::new("orders", LogFormat::Json, clock.clone(), sink.clone());
    let payments = ServiceLogger::new("payments", LogFormat::Kv, clock, sink);

    let order42 = BTreeMap::from([("order_id".to_string(), "42".to_string())]);
    let order43 = BTreeMap::from([("order_id".to_string(), "43".to_string())]);
    println!(
        "orders.log(INFO) -> {}",
        orders.log(LogLevel::Info, "order created", &order42)
    );
    now.set(1_010);
    println!(
        "payments.log(ERROR) -> {}",
        payments.log(LogLevel::Error, "card declined", &order42)
    );
    now.set(1_020);
    let _ = orders.log(LogLevel::Debug, "cache miss", &order43);
    now.set(1_030);
    let _ = payments.log(LogLevel::Warn, "slow gateway", &order43);
    // Edge case: a line in neither format is counted and dropped, not crashed on.
    println!(
        "ingest(\"not a log line\") -> {}",
        logs.ingest("payments", "not a log line")
    );
    println!(
        "records {}, dropped {}",
        logs.records().len(),
        logs.dropped_count()
    );

    let show = |label: &str, q: LogQuery| match logs.query(&q) {
        Ok(hits) => println!(
            "{label} -> {:?}",
            hits.iter()
                .map(|r| format!(
                    "{} {} {} {:?}",
                    r.timestamp_ms, r.service, r.level, r.message
                ))
                .collect::<Vec<_>>()
        ),
        Err(e) => println!("{label} -> error: {e}"),
    };
    // Both formats were parsed into one shape, so one query spans both services.
    show(
        "query(order_id=42)",
        LogQuery::new().field("order_id", "42"),
    );
    show("query(min_level WARN)", LogQuery::new().min_level("WARN"));
    show(
        "query(service orders, 1000..1015)",
        LogQuery::new().service("orders").time_range(1_000, 1_015),
    );
    println!(
        "count_by_level(all) -> {:?}",
        logs.count_by_level(&LogQuery::new())
    );

    println!(
        "parse_line(kv) -> {:?}",
        parse_line("billing", "ts=5 level=INFO msg=\"invoice sent\" invoice=9")
            .map(|r| (r.message, r.fields))
    );

    // Error paths.
    show("query(min_level LOUD)", LogQuery::new().min_level("LOUD"));
    show(
        "query(time_range 20..10)",
        LogQuery::new().time_range(20, 10),
    );
}
