//! Every case of the observability fixtures: `distributedtracing.json`,
//! `logaggregation.json` and `correlationid.json`.
//!
//! Author: Animesh Kumar Dubey

use std::cell::{Cell, RefCell};
use std::collections::{BTreeMap, HashMap};
use std::rc::Rc;

use serde_json::{json, Value};

use designpatterns::microservices::correlationid::{
    self as cid, CorrelationMiddleware, Handler, Request, Response,
};
use designpatterns::microservices::distributedtracing::{
    build_trace, format_traceparent, inject, parse_traceparent, SequentialIdGenerator, Span,
    SpanCollector, SpanData, SpanStatus, TraceTree, Tracer, TRACEPARENT_HEADER,
};
use designpatterns::microservices::logaggregation::{
    format_json_line, format_key_value_line, parse_line, Aggregator, LogLevel, LogQuery,
};

use crate::fixtures::{load, name, str_of, u64_of};

fn array<'a>(value: &'a Value, field: &str) -> &'a Vec<Value> {
    value[field]
        .as_array()
        .unwrap_or_else(|| panic!("missing array field {field}"))
}

fn string_map(value: &Value) -> BTreeMap<String, String> {
    value
        .as_object()
        .map(|o| {
            o.iter()
                .map(|(k, v)| (k.clone(), v.as_str().expect("string value").to_string()))
                .collect()
        })
        .unwrap_or_default()
}

#[test]
fn distributedtracing_traceparent_cases() {
    let fixture = load("distributedtracing");
    for case in array(&fixture, "traceparent") {
        let got = parse_traceparent(str_of(case, "header")).map(|c| format_traceparent(&c));
        let want = case["expected"].as_str().map(str::to_string);
        assert_eq!(got, want, "{}", name(case));
    }
}

/// `<span id> <parent id or -> <service>:<name> <start>..<end> <STATUS>` plus
/// ` k=v` per attribute, sorted by key.
fn collected_line(s: &SpanData) -> String {
    let mut line = format!(
        "{} {} {}:{} {}..{} {}",
        s.span_id,
        s.parent_id.as_deref().unwrap_or("-"),
        s.service,
        s.name,
        s.start_ms,
        s.end_ms,
        s.status.as_str()
    );
    for (k, v) in &s.attributes {
        line.push_str(&format!(" {k}={v}"));
    }
    line
}

fn path_names(tree: &TraceTree) -> Vec<String> {
    tree.critical_path()
        .iter()
        .map(|n| format!("{}:{}", n.span.service, n.span.name))
        .collect()
}

/// One script: a shared clock, id generator and collector, and one tracer
/// per service.
struct TracingWorld {
    now: Rc<Cell<u64>>,
    ids: Rc<SequentialIdGenerator>,
    collector: Rc<SpanCollector>,
    tracers: HashMap<String, Tracer>,
    spans: HashMap<String, Span>,
}

impl TracingWorld {
    fn new() -> Self {
        TracingWorld {
            now: Rc::new(Cell::new(0)),
            ids: Rc::new(SequentialIdGenerator::new()),
            collector: Rc::new(SpanCollector::new()),
            tracers: HashMap::new(),
            spans: HashMap::new(),
        }
    }

    fn tracer(&mut self, service: &str) -> &Tracer {
        let (now, ids, collector) = (self.now.clone(), self.ids.clone(), self.collector.clone());
        self.tracers
            .entry(service.to_string())
            .or_insert_with(|| Tracer::new(service, Rc::new(move || now.get()), ids, collector))
    }

    fn started(&mut self, handle: &str, span: Span) -> Value {
        let header = format_traceparent(span.context());
        self.spans.insert(handle.to_string(), span);
        json!(header)
    }

    fn span(&mut self, handle: &Value) -> &mut Span {
        self.spans
            .get_mut(handle.as_str().unwrap())
            .expect("known span handle")
    }

    fn run(&mut self, op: &[Value]) -> Value {
        let s = |i: usize| op[i].as_str().unwrap().to_string();
        let error_or_null = |failed: bool| if failed { json!("error") } else { Value::Null };
        match op[0].as_str().unwrap() {
            "advance" => {
                self.now.set(self.now.get() + op[1].as_u64().unwrap());
                Value::Null
            }
            "start" => {
                let parent = op[4].as_str().map(|h| self.spans[h].context().clone());
                let span = self.tracer(&s(2)).start_span(&s(3), parent.as_ref());
                self.started(&s(1), span)
            }
            "start_via_header" => {
                let mut headers = BTreeMap::new();
                inject(self.spans[&s(4)].context(), &mut headers);
                let span = self.tracer(&s(2)).start_span_from_headers(&s(3), &headers);
                self.started(&s(1), span)
            }
            "start_from_header" => {
                let mut headers = BTreeMap::new();
                if let Some(h) = op[4].as_str() {
                    headers.insert(TRACEPARENT_HEADER.to_string(), h.to_string());
                }
                let span = self.tracer(&s(2)).start_span_from_headers(&s(3), &headers);
                self.started(&s(1), span)
            }
            "attr" => {
                let failed = self.span(&op[1]).set_attribute(&s(2), &s(3)).is_err();
                error_or_null(failed)
            }
            "status" => {
                let failed = match SpanStatus::parse(&s(2)) {
                    Ok(status) => self.span(&op[1]).set_status(status).is_err(),
                    Err(_) => true,
                };
                error_or_null(failed)
            }
            "end" => error_or_null(self.span(&op[1]).end().is_err()),
            "collected" => json!(self
                .collector
                .spans()
                .iter()
                .map(collected_line)
                .collect::<Vec<_>>()),
            kind @ ("tree" | "critical_path") => {
                let trace_id = self.span(&op[1]).trace_id().to_string();
                let tree = build_trace(&self.collector.trace(&trace_id)).expect("valid trace");
                if kind == "tree" {
                    json!(tree.render())
                } else {
                    json!(path_names(&tree))
                }
            }
            other => panic!("unknown op {other}"),
        }
    }
}

#[test]
fn distributedtracing_script_cases() {
    let fixture = load("distributedtracing");
    for case in array(&fixture, "scripts") {
        let mut world = TracingWorld::new();
        let expected = array(case, "expected");
        for (i, op) in array(case, "ops").iter().enumerate() {
            let got = world.run(op.as_array().unwrap());
            assert_eq!(got, expected[i], "{} op {i} {op}", name(case));
        }
    }
}

#[test]
fn distributedtracing_tree_cases() {
    let fixture = load("distributedtracing");
    for case in array(&fixture, "trees") {
        let spans: Vec<SpanData> = array(case, "spans")
            .iter()
            .map(|s| SpanData {
                trace_id: str_of(s, "trace_id").to_string(),
                span_id: str_of(s, "span_id").to_string(),
                parent_id: s["parent_id"].as_str().map(str::to_string),
                name: str_of(s, "name").to_string(),
                service: str_of(s, "service").to_string(),
                start_ms: u64_of(s, "start_ms"),
                end_ms: u64_of(s, "end_ms"),
                status: SpanStatus::parse(str_of(s, "status")).unwrap(),
                attributes: BTreeMap::new(),
            })
            .collect();
        let result = build_trace(&spans);
        if case["expected"] == "error" {
            assert!(result.is_err(), "{}: expected an error", name(case));
            continue;
        }
        let tree = result.unwrap_or_else(|e| panic!("{}: {e}", name(case)));
        assert_eq!(
            json!(tree.render()),
            case["expected"]["tree"],
            "{}",
            name(case)
        );
        assert_eq!(
            json!(path_names(&tree)),
            case["expected"]["critical_path"],
            "{}",
            name(case)
        );
    }
}

#[test]
fn logaggregation_parse_cases() {
    let fixture = load("logaggregation");
    for case in array(&fixture, "parse") {
        let got = parse_line(str_of(case, "service"), str_of(case, "line")).map(|r| {
            json!({
                "ts": r.timestamp_ms,
                "service": r.service,
                "level": r.level.as_str(),
                "message": r.message,
                "fields": r.fields,
            })
        });
        assert_eq!(
            got.unwrap_or(Value::Null),
            case["expected"],
            "{}",
            name(case)
        );
    }
}

#[test]
fn logaggregation_format_cases() {
    let fixture = load("logaggregation");
    for case in array(&fixture, "format") {
        let level = LogLevel::parse(str_of(case, "level")).unwrap();
        let (ts, msg, fields) = (
            u64_of(case, "ts"),
            str_of(case, "message"),
            string_map(&case["fields"]),
        );
        assert_eq!(
            format_json_line(ts, level, msg, &fields),
            str_of(case, "json"),
            "{}",
            name(case)
        );
        assert_eq!(
            format_key_value_line(ts, level, msg, &fields),
            str_of(case, "kv"),
            "{}",
            name(case)
        );
    }
}

fn to_query(q: &Value) -> LogQuery {
    LogQuery {
        service: q["service"].as_str().map(str::to_string),
        min_level: q["min_level"].as_str().map(str::to_string),
        from_ts: q["from_ts"].as_u64(),
        to_ts: q["to_ts"].as_u64(),
        fields: string_map(&q["fields"]),
    }
}

#[test]
fn logaggregation_query_cases() {
    let fixture = load("logaggregation");
    for case in array(&fixture, "cases") {
        let agg = Aggregator::new();
        for line in array(case, "lines") {
            agg.ingest(line[0].as_str().unwrap(), line[1].as_str().unwrap());
        }
        assert_eq!(
            agg.dropped_count() as u64,
            u64_of(case, "expected_dropped"),
            "{}",
            name(case)
        );
        let counts: BTreeMap<String, usize> = agg
            .count_by_level(&LogQuery::new())
            .unwrap()
            .into_iter()
            .map(|(level, n)| (level.as_str().to_string(), n))
            .collect();
        assert_eq!(json!(counts), case["expected_counts"], "{}", name(case));
        for q in array(case, "queries") {
            let result = agg.query(&to_query(&q["query"]));
            if q["expected"] == "error" {
                assert!(
                    result.is_err(),
                    "{}: {} should fail",
                    name(case),
                    q["query"]
                );
                continue;
            }
            let got: Vec<String> = result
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
                .collect();
            assert_eq!(json!(got), q["expected"], "{}: {}", name(case), q["query"]);
        }
    }
}

/// Gateway (JSON logs) -> orders (key=value) -> payments (key=value) at a
/// constant clock of 1000, as the contract describes.
fn checkout_chain(logs: Rc<RefCell<Vec<String>>>) -> Handler {
    let sink: cid::Sink = Rc::new(move |service: &str, line: &str| {
        logs.borrow_mut().push(format!("{service}|{line}"))
    });
    let clock: cid::Clock = Rc::new(|| 1000);
    let fields = |k: &str, v: &str| BTreeMap::from([(k.to_string(), v.to_string())]);
    let payments = CorrelationMiddleware::new(
        "payments",
        cid::sequential_ids("pay-"),
        clock.clone(),
        sink.clone(),
        cid::LogFormat::Kv,
    )
    .wrap(move |_, ctx| {
        ctx.log("INFO", "payment captured", &fields("amount_cents", "1999"))
            .unwrap();
        Response::new(200, "paid")
    });
    let orders = CorrelationMiddleware::new(
        "orders",
        cid::sequential_ids("ord-"),
        clock.clone(),
        sink.clone(),
        cid::LogFormat::Kv,
    )
    .wrap(move |_, ctx| {
        ctx.log("INFO", "creating order", &fields("order_id", "42"))
            .unwrap();
        ctx.call(&payments, &Request::new("POST", "/payments"));
        Response::new(201, "order 42")
    });
    CorrelationMiddleware::new(
        "gateway",
        cid::sequential_ids("gw-"),
        clock,
        sink,
        cid::LogFormat::Json,
    )
    .wrap(move |req, ctx| {
        ctx.log("INFO", "request received", &fields("path", &req.path))
            .unwrap();
        let resp = ctx.call(&orders, &Request::new("POST", "/orders"));
        ctx.log(
            "INFO",
            "request completed",
            &fields("status", &resp.status.to_string()),
        )
        .unwrap();
        Response::new(resp.status, &resp.body)
    })
}

#[test]
fn correlationid_validation_cases() {
    let fixture = load("correlationid");
    for case in array(&fixture, "validation") {
        assert_eq!(
            cid::is_valid_correlation_id(str_of(case, "value")),
            case["expected"].as_bool().unwrap(),
            "{}",
            name(case)
        );
    }
}

#[test]
fn correlationid_request_cases() {
    let fixture = load("correlationid");
    for case in array(&fixture, "requests") {
        let logs = Rc::new(RefCell::new(Vec::new()));
        let gateway = checkout_chain(logs.clone());
        let mut request = Request::new("GET", "/checkout");
        request.headers = string_map(&case["headers"]);
        let response = gateway(&request);
        let expected = &case["expected"];
        assert_eq!(
            response.header(cid::CORRELATION_HEADER),
            expected["response_header"].as_str(),
            "{}",
            name(case)
        );
        assert_eq!(
            u64::from(response.status),
            u64_of(expected, "status"),
            "{}",
            name(case)
        );
        assert_eq!(json!(*logs.borrow()), expected["logs"], "{}", name(case));
    }
}
