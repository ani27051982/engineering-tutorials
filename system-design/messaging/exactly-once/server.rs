//! The ledger service's HTTP API.
//!
//! | Method and path | Answer |
//! |---|---|
//! | `GET /health` | `{"status":"ok"}` |
//! | `POST /payments` | body `{"payment_id":"p-1","account":"acct-7","amount_cents":500}`, optional `Idempotency-Key` header (default: the payment id). `201` applied; `200` with `Idempotent-Replayed: true` for a repeat; `200` `already_applied` when the payment id is in the ledger under another key; `409` when the key or the payment id was used for a different body; `400` bad JSON; `422` bad fields; `503` the partition has no leader, or too many payments to remember |
//! | `GET /accounts/<account>` | balance, partition |
//! | `GET /partitions` | per partition: log end, high watermark, last stable offset, committed offset, lag, inbox rows, producers, owner |
//! | `GET /log/<p>?isolation=read_committed\|read_uncommitted&from=0&max=50` | the records a reader with that isolation sees |
//! | `GET /stats` | running totals: applied, duplicates caught per layer, ledger and card totals |
//! | `POST /admin/faults?lose_ack=1&card_timeout=1&crash_before_commit=1` | arm one-shot faults |
//! | `POST /admin/failover?partition=1&refuse=3` | leader failover on a partition; with `refuse` it then refuses that many produce requests |
//! | `POST /admin/rebalance?consumers=1` | change the sink instances; partitions (and their inbox shards) move |
//! | `POST /admin/aborted-txn?account=acct-1&amount_cents=100` | write a payment in a transaction and abort it |
//! | `GET /metrics` | Prometheus text (`eos_*`) |
//!
//! Every response carries an `X-Request-Id` (the client's, if sane, or
//! `req-<n>`) and every request writes one JSON log line with it. (A request
//! that could not be read, such as one without an end, is answered by
//! [`crate::http`] without either.)
//!
//! Author: Animesh Kumar Dubey

use crate::broker::{Isolation, Kind};
use crate::http::{json_string, Handler, Request, Response};
use crate::ledger::Payment;
use crate::metrics::{render_scalar, Histogram, LabeledCounter, LabeledGauge, LogBuffer, LogLine};
use crate::pipeline::{Layer, Outcome, Pipeline, Receipt, TOPIC};
use std::collections::BTreeMap;
use std::io::Write as _;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Instant, SystemTime, UNIX_EPOCH};

/// Largest accepted amount, cents.
pub const MAX_AMOUNT_CENTS: i64 = 100_000_000;
/// Lines kept by [`Service::recent_logs`].
pub const LOG_LINES_KEPT: usize = 512;
/// Most sink instances `/admin/rebalance` accepts.
pub const MAX_CONSUMERS: usize = 64;

const ENDPOINTS: [&str; 9] = [
    "health",
    "metrics",
    "payments",
    "accounts",
    "partitions",
    "log",
    "stats",
    "admin",
    "other",
];

fn endpoint(path: &str) -> &'static str {
    let first = path.trim_matches('/').split('/').next().unwrap_or("");
    ENDPOINTS
        .iter()
        .find(|e| **e == first)
        .copied()
        .unwrap_or("other")
}

/// Ids, accounts and keys: 1 to 64 of `[A-Za-z0-9._-]`.
pub fn sane_id(s: &str) -> bool {
    !s.is_empty()
        && s.len() <= 64
        && s.bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_' || b == b'.')
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

/// A JSON value from [`parse_flat_json`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum JsonValue {
    /// A string.
    Str(String),
    /// An integer.
    Int(i64),
}

/// Parse a flat JSON object whose values are strings or integers (all the
/// payment API needs; std only, so no serde in the service).
pub fn parse_flat_json(s: &str) -> Option<BTreeMap<String, JsonValue>> {
    let b = s.trim().as_bytes();
    let mut i = 0;
    let ws = |i: &mut usize| {
        while *i < b.len() && b[*i].is_ascii_whitespace() {
            *i += 1;
        }
    };
    let string = |i: &mut usize| -> Option<String> {
        if b.get(*i) != Some(&b'"') {
            return None;
        }
        *i += 1;
        let mut out = Vec::new();
        loop {
            match *b.get(*i)? {
                b'"' => {
                    *i += 1;
                    return String::from_utf8(out).ok();
                }
                b'\\' => {
                    let c = *b.get(*i + 1)?;
                    out.push(match c {
                        b'"' | b'\\' | b'/' => c,
                        b'n' => b'\n',
                        b't' => b'\t',
                        _ => return None,
                    });
                    *i += 2;
                }
                c => {
                    out.push(c);
                    *i += 1;
                }
            }
        }
    };
    let mut map = BTreeMap::new();
    ws(&mut i);
    if b.get(i) != Some(&b'{') {
        return None;
    }
    i += 1;
    ws(&mut i);
    if b.get(i) == Some(&b'}') {
        return (i + 1 == b.len()).then_some(map);
    }
    loop {
        ws(&mut i);
        let k = string(&mut i)?;
        ws(&mut i);
        if b.get(i) != Some(&b':') {
            return None;
        }
        i += 1;
        ws(&mut i);
        let v = if b.get(i) == Some(&b'"') {
            JsonValue::Str(string(&mut i)?)
        } else {
            let start = i;
            if b.get(i) == Some(&b'-') {
                i += 1;
            }
            while i < b.len() && b[i].is_ascii_digit() {
                i += 1;
            }
            JsonValue::Int(std::str::from_utf8(&b[start..i]).ok()?.parse().ok()?)
        };
        map.insert(k, v);
        ws(&mut i);
        match b.get(i) {
            Some(b',') => i += 1,
            Some(b'}') => return (i + 1 == b.len()).then_some(map),
            _ => return None,
        }
    }
}

/// The service's own metrics.
pub struct ServiceMetrics {
    /// HTTP requests by endpoint and status.
    pub requests: LabeledCounter,
    /// Payment requests by outcome.
    pub payments: LabeledCounter,
    /// Admin actions by action.
    pub admin: LabeledCounter,
    /// Request latency in microseconds.
    pub latency_us: Histogram,
}

/// The ledger service.
pub struct Service {
    pipeline: Mutex<Pipeline>,
    metrics: ServiceMetrics,
    next_request: AtomicU64,
    started: Instant,
    logs: LogBuffer,
    log_to_stderr: AtomicBool,
}

impl Service {
    /// A service with `partitions` partitions and `consumers` sink instances.
    pub fn new(partitions: u32, consumers: usize) -> Self {
        Service {
            pipeline: Mutex::new(Pipeline::new(partitions, consumers)),
            metrics: ServiceMetrics {
                requests: LabeledCounter::new(&["endpoint", "status"]),
                payments: LabeledCounter::new(&["outcome"]),
                admin: LabeledCounter::new(&["action"]),
                latency_us: Histogram::latency_us(),
            },
            next_request: AtomicU64::new(0),
            started: Instant::now(),
            logs: LogBuffer::new(LOG_LINES_KEPT),
            log_to_stderr: AtomicBool::new(false),
        }
    }

    /// The pipeline (locked).
    pub fn pipeline(&self) -> MutexGuard<'_, Pipeline> {
        self.pipeline.lock().unwrap_or_else(|p| p.into_inner())
    }

    /// The service's metrics.
    pub fn metrics(&self) -> &ServiceMetrics {
        &self.metrics
    }

    /// Also write every log line to standard error.
    pub fn log_to_stderr(&self, on: bool) {
        self.log_to_stderr.store(on, Ordering::Relaxed);
    }

    /// The last [`LOG_LINES_KEPT`] log lines, oldest first.
    pub fn recent_logs(&self) -> Vec<String> {
        self.logs.lines()
    }

    /// This service as an HTTP handler: request id, one log line per
    /// request, latency histogram.
    pub fn handler(self: Arc<Self>) -> Handler {
        Arc::new(move |req: &Request| {
            let rid = match req.header("x-request-id") {
                Some(id) if sane_id(id) => id.to_string(),
                _ => format!(
                    "req-{}",
                    self.next_request.fetch_add(1, Ordering::Relaxed) + 1
                ),
            };
            let started = Instant::now();
            let (resp, detail) = self.route(req);
            let us = started.elapsed().as_micros() as u64;
            self.metrics
                .requests
                .add(&[endpoint(&req.path), &resp.status.to_string()], 1);
            self.metrics.latency_us.observe(us);
            let level = match resp.status {
                500.. => "error",
                400.. => "warn",
                _ => "info",
            };
            let mut line = LogLine::new(now_ms(), level, "request")
                .str("request_id", &rid)
                .str("method", &req.method)
                .str("path", &req.path);
            for (k, v) in &detail {
                line = line.str(k, v);
            }
            line = line
                .num("status", resp.status as u64)
                .num("duration_us", us);
            if resp.status >= 400 {
                line = line.str("error", &resp.body);
            }
            let line = line.finish();
            if self.log_to_stderr.load(Ordering::Relaxed) {
                // Not `eprintln!`: it panics when standard error is closed,
                // and the client of a payment that was just applied would be
                // told that it failed.
                let _ = writeln!(std::io::stderr(), "{line}");
            }
            self.logs.push(line);
            resp.with_header("X-Request-Id", &rid)
        })
    }

    /// Route one request (no sockets needed).
    pub fn handle(&self, req: &Request) -> Response {
        self.route(req).0
    }

    fn route(&self, req: &Request) -> (Response, Vec<(&'static str, String)>) {
        let segments: Vec<&str> = req.path.trim_matches('/').split('/').collect();
        let r = match (req.method.as_str(), segments.as_slice()) {
            ("GET", ["health"]) => Response::json(200, "{\"status\":\"ok\"}".into()),
            ("GET", ["metrics"]) => Response::text(
                200,
                "text/plain; version=0.0.4; charset=utf-8",
                self.render_metrics(),
            ),
            ("POST", ["payments"]) => return self.pay(req),
            ("GET", ["accounts", a]) => self.account(a),
            ("GET", ["partitions"]) => Response::json(200, self.partitions_json()),
            ("GET", ["log", p]) => self.log(p, req),
            ("GET", ["stats"]) => Response::json(200, self.stats_json()),
            ("POST", ["admin", action]) => {
                let r = self.admin(action, req);
                if r.status == 200 {
                    self.metrics.admin.add(&[action], 1);
                }
                r
            }
            (_, ["payments"] | ["admin", _]) => {
                Response::error(405, "method not allowed").with_header("Allow", "POST")
            }
            (
                _,
                ["health"]
                | ["metrics"]
                | ["accounts", _]
                | ["partitions"]
                | ["log", _]
                | ["stats"],
            ) => Response::error(405, "method not allowed").with_header("Allow", "GET"),
            _ => Response::error(404, "no such endpoint"),
        };
        (r, Vec::new())
    }

    fn pay(&self, req: &Request) -> (Response, Vec<(&'static str, String)>) {
        let body = String::from_utf8_lossy(&req.body);
        let Some(map) = parse_flat_json(&body) else {
            self.metrics.payments.add(&["bad_request"], 1);
            return (
                Response::error(400, "body must be a flat JSON object"),
                vec![],
            );
        };
        let s = |k: &str| match map.get(k) {
            Some(JsonValue::Str(v)) if sane_id(v) => Some(v.clone()),
            _ => None,
        };
        let (Some(id), Some(account)) = (s("payment_id"), s("account")) else {
            self.metrics.payments.add(&["invalid"], 1);
            return (
                Response::error(
                    422,
                    "payment_id and account must be 1 to 64 of [A-Za-z0-9._-]",
                ),
                vec![],
            );
        };
        let amount = match map.get("amount_cents") {
            Some(JsonValue::Int(a)) if (1..=MAX_AMOUNT_CENTS).contains(a) => *a,
            _ => {
                self.metrics.payments.add(&["invalid"], 1);
                return (
                    Response::error(422, "amount_cents must be an integer from 1 to 100000000"),
                    vec![("payment_id", id)],
                );
            }
        };
        let key = match req.header("idempotency-key") {
            None => id.clone(),
            Some(k) if sane_id(k) => k.to_string(),
            Some(_) => {
                self.metrics.payments.add(&["invalid"], 1);
                return (
                    Response::error(422, "Idempotency-Key must be 1 to 64 of [A-Za-z0-9._-]"),
                    vec![("payment_id", id)],
                );
            }
        };
        let p = Payment {
            id: id.clone(),
            account,
            amount,
        };
        let outcome = {
            let mut pl = self.pipeline();
            pl.advance_to(self.started.elapsed().as_millis() as u64);
            pl.pay(&key, &p)
        };
        let mut detail = vec![("payment_id", id), ("idempotency_key", key)];
        let (label, resp) = match &outcome {
            Outcome::Applied(r) => ("applied", Response::json(201, receipt_json("applied", r))),
            Outcome::Replayed(r) => (
                "replayed",
                Response::json(200, receipt_json("replayed", r))
                    .with_header("Idempotent-Replayed", "true"),
            ),
            Outcome::AlreadyApplied(r) => (
                "already_applied",
                Response::json(200, receipt_json("already_applied", r)),
            ),
            Outcome::Conflict => (
                "conflict",
                Response::error(
                    409,
                    "idempotency key or payment id already used for a different request",
                ),
            ),
            Outcome::Unavailable(e) => (
                "unavailable",
                Response::error(503, e).with_header("Retry-After", "1"),
            ),
        };
        self.metrics.payments.add(&[label], 1);
        detail.push(("outcome", label.to_string()));
        if let Outcome::Applied(r) | Outcome::Replayed(r) | Outcome::AlreadyApplied(r) = &outcome {
            detail.push(("partition", r.partition.to_string()));
            detail.push(("offset", r.offset.to_string()));
        }
        (resp, detail)
    }

    fn account(&self, a: &str) -> Response {
        if !sane_id(a) {
            return Response::error(400, "account must be 1 to 64 of [A-Za-z0-9._-]");
        }
        let (balance, p) = self.pipeline().balance(a);
        Response::json(
            200,
            format!(
                "{{\"account\":{},\"partition\":{p},\"balance_cents\":{balance}}}",
                json_string(a)
            ),
        )
    }

    fn log(&self, p: &str, req: &Request) -> Response {
        let pl = self.pipeline();
        let Some(p) = p.parse::<u32>().ok().filter(|p| *p < pl.partitions()) else {
            return Response::error(404, "no such partition");
        };
        let iso = match req.param("isolation") {
            None => Isolation::ReadCommitted,
            Some(s) => match Isolation::parse(s) {
                Some(i) => i,
                None => {
                    return Response::error(
                        400,
                        "isolation must be read_committed or read_uncommitted",
                    )
                }
            },
        };
        let from = req
            .param("from")
            .and_then(|v| v.parse().ok())
            .unwrap_or(0u64);
        let max = req
            .param("max")
            .and_then(|v| v.parse().ok())
            .unwrap_or(50usize)
            .min(1_000);
        let records: Vec<String> = pl
            .log(p, iso, from, max)
            .iter()
            .map(|r| {
                let kind = match r.kind {
                    Kind::Data => "data",
                    Kind::Commit => "commit_marker",
                    Kind::Abort => "abort_marker",
                };
                format!(
                    "{{\"offset\":{},\"kind\":\"{kind}\",\"key\":{},\"value\":{},\"pid\":{},\"seq\":{},\"transactional\":{}}}",
                    r.offset,
                    json_string(&r.key),
                    json_string(&r.value),
                    r.pid,
                    r.seq.map(|s| s.to_string()).unwrap_or_else(|| "null".into()),
                    r.transactional
                )
            })
            .collect();
        Response::json(
            200,
            format!(
                "{{\"partition\":{p},\"isolation\":\"{}\",\"records\":[{}]}}",
                iso.as_str(),
                records.join(",")
            ),
        )
    }

    fn admin(&self, action: &str, req: &Request) -> Response {
        let mut pl = self.pipeline();
        let num = |k: &str| req.param(k).and_then(|v| v.parse::<u64>().ok());
        match action {
            "faults" => {
                let mut any = false;
                let f = &mut pl.faults;
                for (k, slot) in [
                    ("lose_ack", &mut f.lose_ack),
                    ("card_timeout", &mut f.card_timeout),
                    ("crash_before_commit", &mut f.crash_before_commit),
                ] {
                    if let Some(n) = num(k).filter(|n| *n <= 100) {
                        *slot = n as u32;
                        any = true;
                    }
                }
                if !any {
                    return Response::error(
                        400,
                        "give lose_ack, card_timeout or crash_before_commit (0 to 100)",
                    );
                }
                let f = &pl.faults;
                Response::json(
                    200,
                    format!(
                        "{{\"lose_ack\":{},\"card_timeout\":{},\"crash_before_commit\":{}}}",
                        f.lose_ack, f.card_timeout, f.crash_before_commit
                    ),
                )
            }
            "failover" => match num("partition").filter(|p| *p < pl.partitions() as u64) {
                Some(p) => {
                    let refuse = match req.param("refuse") {
                        None => 0,
                        Some(_) => match num("refuse").filter(|n| *n <= 100) {
                            Some(n) => n as u32,
                            None => return Response::error(400, "refuse must be 0 to 100"),
                        },
                    };
                    let lost = pl.fail_over_slowly(p as u32, refuse);
                    Response::json(
                        200,
                        format!("{{\"partition\":{p},\"records_lost\":{lost}}}"),
                    )
                }
                None => Response::error(400, "partition must name a partition"),
            },
            "rebalance" => {
                match num("consumers").filter(|c| (1..=MAX_CONSUMERS as u64).contains(c)) {
                    Some(c) => {
                        let moves: Vec<String> = pl
                            .rebalance(c as usize)
                            .iter()
                            .map(|(p, from, to)| {
                                format!(
                                    "{{\"partition\":{p},\"from\":{},\"to\":{}}}",
                                    json_string(from),
                                    json_string(to)
                                )
                            })
                            .collect();
                        Response::json(
                        200,
                        format!(
                            "{{\"generation\":{},\"moves\":[{}],\"inbox_moved_with_partition\":true}}",
                            pl.group().generation,
                            moves.join(",")
                        ),
                    )
                    }
                    None => Response::error(400, "consumers must be 1 to 64"),
                }
            }
            "aborted-txn" => {
                let account = req.param("account").unwrap_or("acct-demo");
                let amount = num("amount_cents").unwrap_or(100) as i64;
                if !sane_id(account) || !(1..=MAX_AMOUNT_CENTS).contains(&amount) {
                    return Response::error(400, "bad account or amount_cents");
                }
                let n = pl.totals().applied;
                let p = Payment {
                    id: format!("aborted-{n}-{}", pl.broker().partition(TOPIC, 0).end()),
                    account: account.to_string(),
                    amount,
                };
                let (part, offset) = pl.aborted_txn(&p);
                let balance = pl.balance(account).0;
                Response::json(
                    200,
                    format!(
                        "{{\"partition\":{part},\"offset\":{offset},\"payment_id\":{},\"aborted\":true,\"balance_cents\":{balance}}}",
                        json_string(&p.id)
                    ),
                )
            }
            _ => Response::error(404, "no such admin action"),
        }
    }

    /// Per-partition state as JSON.
    pub fn partitions_json(&self) -> String {
        let pl = self.pipeline();
        let items: Vec<String> = (0..pl.partitions())
            .map(|p| {
                let part = pl.broker().partition(TOPIC, p);
                let shard = &pl.ledger().shards[&p];
                let committed = pl.committed(p);
                format!(
                    "{{\"partition\":{p},\"log_end\":{},\"high_watermark\":{},\"last_stable_offset\":{},\"committed\":{committed},\"lag\":{},\"inbox_rows\":{},\"producers\":{},\"aborted_txns\":{},\"owner\":{}}}",
                    part.end(),
                    part.high_watermark(),
                    part.last_stable_offset(),
                    part.high_watermark().saturating_sub(committed),
                    shard.inbox.len(),
                    part.producers().len(),
                    part.aborted().len(),
                    json_string(pl.group().owner(p).unwrap_or(""))
                )
            })
            .collect();
        format!("{{\"partitions\":[{}]}}", items.join(","))
    }

    /// Running totals as JSON.
    pub fn stats_json(&self) -> String {
        let pl = self.pipeline();
        let t = pl.totals();
        let caught: Vec<String> = Layer::ALL
            .iter()
            .map(|l| {
                format!(
                    "\"{}\":{}",
                    l.as_str(),
                    t.caught.get(l).copied().unwrap_or(0)
                )
            })
            .collect();
        format!(
            "{{\"applied\":{},\"produce_requests\":{},\"producer_retries\":{},\"sink_crashes\":{},\"conflicts\":{},\"duplicates_caught\":{{{}}},\"ledger_total_cents\":{},\"card_charged_cents\":{},\"card_charges\":{},\"api_keys_held\":{}}}",
            t.applied,
            t.produce_requests,
            t.producer_retries,
            t.sink_crashes,
            t.conflicts,
            caught.join(","),
            pl.ledger().total(),
            pl.card().total(),
            pl.card().effects().len(),
            pl.api_keys_held()
        )
    }

    /// The metrics in the Prometheus text format.
    pub fn render_metrics(&self) -> String {
        let mut out = String::new();
        {
            let pl = self.pipeline();
            let t = pl.totals();
            let scalars: [(&str, &str, &str, i64); 11] = [
                (
                    "eos_ledger_applied_total",
                    "Payments applied to the ledger.",
                    "counter",
                    t.applied as i64,
                ),
                (
                    "eos_produce_requests_total",
                    "Produce requests sent, retries included.",
                    "counter",
                    t.produce_requests as i64,
                ),
                (
                    "eos_producer_retries_total",
                    "Produce retries after a lost or failed ack.",
                    "counter",
                    t.producer_retries as i64,
                ),
                (
                    "eos_sink_crashes_total",
                    "Sink crashes between the local commit and the offset commit.",
                    "counter",
                    t.sink_crashes as i64,
                ),
                (
                    "eos_ledger_total_cents",
                    "Sum of all ledger balances.",
                    "gauge",
                    pl.ledger().total(),
                ),
                (
                    "eos_card_charged_cents",
                    "Sum of all card charges.",
                    "gauge",
                    pl.card().total(),
                ),
                (
                    "eos_ledger_minus_card_cents",
                    "Ledger total minus card total; anything but 0 is a duplicate or a loss.",
                    "gauge",
                    pl.ledger().total() - pl.card().total(),
                ),
                (
                    "eos_card_charges_total",
                    "Distinct card charges made.",
                    "counter",
                    pl.card().effects().len() as i64,
                ),
                (
                    "eos_api_keys_held",
                    "API idempotency keys remembered.",
                    "gauge",
                    pl.api_keys_held() as i64,
                ),
                (
                    "eos_payments_remembered",
                    "Payments of the last 24 h; at 400,000 new ones are refused.",
                    "gauge",
                    pl.payments_remembered() as i64,
                ),
                (
                    "eos_open_transactions",
                    "Transactions open on the payments topic.",
                    "gauge",
                    pl.open_transactions() as i64,
                ),
            ];
            for (n, h, k, v) in scalars {
                render_scalar(&mut out, n, h, k, v);
            }
            let caught = LabeledCounter::new(&["layer"]);
            for l in Layer::ALL {
                caught.add(&[l.as_str()], t.caught.get(&l).copied().unwrap_or(0));
            }
            caught.render_into(
                &mut out,
                "eos_duplicates_caught_total",
                "Duplicates stopped, by the layer that stopped them.",
            );
            let inbox = LabeledGauge::new(&["partition"]);
            let lag = LabeledGauge::new(&["partition"]);
            let lso_gap = LabeledGauge::new(&["partition"]);
            for p in 0..pl.partitions() {
                let label = p.to_string();
                let part = pl.broker().partition(TOPIC, p);
                inbox.set(&[&label], pl.ledger().shards[&p].inbox.len() as i64);
                lag.set(
                    &[&label],
                    part.high_watermark().saturating_sub(pl.committed(p)) as i64,
                );
                lso_gap.set(
                    &[&label],
                    part.high_watermark()
                        .saturating_sub(part.last_stable_offset()) as i64,
                );
            }
            inbox.render_into(
                &mut out,
                "eos_inbox_rows",
                "Inbox rows held, per partition.",
            );
            lag.render_into(
                &mut out,
                "eos_consumer_lag_records",
                "High watermark minus the sink's committed offset, per partition.",
            );
            lso_gap.render_into(&mut out, "eos_lso_gap_records", "High watermark minus last stable offset (records held back by open transactions), per partition.");
        }
        self.metrics.payments.render_into(
            &mut out,
            "eos_payments_total",
            "Payment requests by outcome (applied, replayed, already_applied, conflict, invalid, bad_request, unavailable).",
        );
        self.metrics.admin.render_into(
            &mut out,
            "eos_admin_actions_total",
            "Admin actions by action.",
        );
        self.metrics.requests.render_into(
            &mut out,
            "eos_http_requests_total",
            "HTTP requests by endpoint and status.",
        );
        self.metrics.latency_us.render(
            &mut out,
            "eos_request_duration_seconds",
            "Time to handle one request.",
            1e6,
        );
        out
    }
}

fn receipt_json(status: &str, r: &Receipt) -> String {
    let caught: Vec<String> = r
        .caught
        .iter()
        .map(|(l, n)| format!("\"{}\":{n}", l.as_str()))
        .collect();
    format!(
        "{{\"status\":\"{status}\",\"payment_id\":{},\"partition\":{},\"offset\":{},\"attempts\":{},\"balance_cents\":{},\"charge_id\":{},\"duplicates_caught\":{{{}}}}}",
        json_string(&r.payment_id),
        r.partition,
        r.offset,
        r.attempts,
        r.balance_cents,
        json_string(&r.charge_id),
        caught.join(",")
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    fn req(method: &str, path: &str, headers: &[(&str, &str)], body: &str) -> Request {
        let (p, q) = path.split_once('?').unwrap_or((path, ""));
        Request {
            method: method.into(),
            path: p.into(),
            query: q
                .split('&')
                .filter(|s| !s.is_empty())
                .map(|kv| {
                    let (k, v) = kv.split_once('=').unwrap_or((kv, ""));
                    (k.to_string(), v.to_string())
                })
                .collect(),
            headers: headers
                .iter()
                .map(|(k, v)| (k.to_ascii_lowercase(), v.to_string()))
                .collect(),
            body: body.as_bytes().to_vec(),
        }
    }

    const P1: &str = r#"{"payment_id":"p-1","account":"acct-1","amount_cents":500}"#;

    #[test]
    fn json_parser() {
        let m = parse_flat_json(r#" { "a" : "x\"y", "b": -12 } "#).unwrap();
        assert_eq!(m["a"], JsonValue::Str("x\"y".into()));
        assert_eq!(m["b"], JsonValue::Int(-12));
        assert_eq!(parse_flat_json("{}").unwrap().len(), 0);
        for bad in [
            "",
            "[]",
            "{\"a\":}",
            "{\"a\":1,}",
            "{\"a\":1} x",
            "{\"a\":true}",
            "{\"a\":1.5}",
        ] {
            assert!(parse_flat_json(bad).is_none(), "{bad}");
        }
    }

    #[test]
    fn pay_replay_conflict() {
        let s = Service::new(4, 2);
        let r = s.handle(&req("POST", "/payments", &[], P1));
        assert_eq!(r.status, 201, "{}", r.body);
        assert!(
            r.body
                .starts_with("{\"status\":\"applied\",\"payment_id\":\"p-1\""),
            "{}",
            r.body
        );
        let r = s.handle(&req("POST", "/payments", &[], P1));
        assert_eq!(r.status, 200);
        assert!(r
            .headers
            .contains(&("Idempotent-Replayed".into(), "true".into())));
        let other = r#"{"payment_id":"p-1","account":"acct-1","amount_cents":900}"#;
        assert_eq!(s.handle(&req("POST", "/payments", &[], other)).status, 409);
        let r = s.handle(&req("POST", "/payments", &[("Idempotency-Key", "k2")], P1));
        assert_eq!(r.status, 200);
        assert!(r.body.contains("\"already_applied\""), "{}", r.body);
        let r = s.handle(&req("GET", "/accounts/acct-1", &[], ""));
        assert!(r.body.ends_with("\"balance_cents\":500}"), "{}", r.body);
        let m = s.render_metrics();
        assert!(
            m.contains("eos_payments_total{outcome=\"applied\"} 1\n"),
            "{m}"
        );
        assert!(m.contains("eos_duplicates_caught_total{layer=\"inbox\"} 1\n"));
        assert!(m.contains("eos_ledger_minus_card_cents 0\n"));
    }

    #[test]
    fn bad_requests() {
        let s = Service::new(4, 2);
        let post = |b: &str| s.handle(&req("POST", "/payments", &[], b)).status;
        assert_eq!(post("not json"), 400);
        assert_eq!(
            post(r#"{"payment_id":"p 1","account":"a","amount_cents":1}"#),
            422
        );
        assert_eq!(
            post(r#"{"payment_id":"p","account":"a","amount_cents":0}"#),
            422
        );
        assert_eq!(post(r#"{"payment_id":"p","account":"a"}"#), 422);
        assert_eq!(
            s.handle(&req(
                "POST",
                "/payments",
                &[("Idempotency-Key", "bad key")],
                P1
            ))
            .status,
            422
        );
        assert_eq!(s.handle(&req("GET", "/payments", &[], "")).status, 405);
        assert_eq!(s.handle(&req("GET", "/log/9", &[], "")).status, 404);
        assert_eq!(
            s.handle(&req("GET", "/log/0?isolation=x", &[], "")).status,
            400
        );
        assert_eq!(s.handle(&req("POST", "/admin/faults", &[], "")).status, 400);
        assert_eq!(
            s.handle(&req("POST", "/admin/failover?partition=7", &[], ""))
                .status,
            400
        );
        assert_eq!(
            s.handle(&req("POST", "/admin/rebalance?consumers=0", &[], ""))
                .status,
            400
        );
        assert_eq!(s.handle(&req("POST", "/admin/zzz", &[], "")).status, 404);
        assert_eq!(s.handle(&req("GET", "/nope", &[], "")).status, 404);
    }

    #[test]
    fn admin_actions_work() {
        let s = Service::new(4, 2);
        let r = s.handle(&req(
            "POST",
            "/admin/aborted-txn?account=acct-1&amount_cents=100",
            &[],
            "",
        ));
        assert_eq!(r.status, 200, "{}", r.body);
        assert!(
            r.body.ends_with("\"aborted\":true,\"balance_cents\":0}"),
            "{}",
            r.body
        );
        let r = s.handle(&req("POST", "/admin/rebalance?consumers=1", &[], ""));
        assert!(r.body.contains("\"moves\":[{"), "{}", r.body);
        let r = s.handle(&req("POST", "/admin/failover?partition=0", &[], ""));
        assert_eq!(r.body, "{\"partition\":0,\"records_lost\":0}");
        let r = s.handle(&req("POST", "/admin/faults?lose_ack=1", &[], ""));
        assert_eq!(
            r.body,
            "{\"lose_ack\":1,\"card_timeout\":0,\"crash_before_commit\":0}"
        );
        assert!(s.partitions_json().contains("\"owner\":\"sink-0\""));
        assert_eq!(endpoint("/random/junk"), "other");
    }
}
