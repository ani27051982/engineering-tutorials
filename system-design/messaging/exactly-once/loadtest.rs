//! The second half of `make load-test`: a short real HTTP run against the
//! ledger service on `127.0.0.1:0`, with duplicates and faults.
//!
//! Before the run, one partition fails over and `faults` of each one-shot
//! fault are armed (lost producer acks, lost card responses, sink crashes
//! before the offset commit). Then `clients` threads each send
//! `per_client` distinct payments; every 10th is sent again with the same
//! key (a client retry) and every 25th again under a new key (a resubmit
//! from another device). Timings depend on the machine, so only
//! correctness is checked:
//!
//! - every request answered (`201` first, `200` for a repeat), no errors;
//! - the ledger total, the card total and the sum of the distinct payments
//!   are equal (no duplicate, no loss);
//! - `/metrics` counts exactly the applied payments and exactly one caught
//!   duplicate per injected fault or resend, in the layer that should
//!   catch it.
//!
//! Author: Animesh Kumar Dubey

use crate::http::{send, Server};
use crate::metrics::Histogram;
use crate::server::Service;
use std::sync::Arc;
use std::thread;
use std::time::Instant;

/// What the HTTP run measured.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HttpRun {
    /// Requests sent (distinct payments plus resends).
    pub requests: u64,
    /// Distinct payments.
    pub payments: u64,
    /// `201` answers.
    pub created: u64,
    /// `200` answers with `Idempotent-Replayed: true`.
    pub replayed: u64,
    /// `200` answers saying `already_applied`.
    pub already_applied: u64,
    /// Transport errors and any other status.
    pub errors: u64,
    /// Faults of each kind armed before the run.
    pub faults: u64,
    /// Wall-clock time of the run.
    pub elapsed_ms: u64,
    /// Requests per second.
    pub req_per_s: u64,
    /// Client-side latency, microseconds.
    pub p50_us: u64,
    /// 95th percentile.
    pub p95_us: u64,
    /// 99th percentile.
    pub p99_us: u64,
    /// Sum of the distinct payments' amounts.
    pub expected_cents: u64,
    /// `eos_ledger_total_cents` after the run.
    pub ledger_cents: u64,
    /// `eos_card_charged_cents` after the run.
    pub card_cents: u64,
    /// `eos_ledger_applied_total` after the run.
    pub metrics_applied: u64,
    /// `eos_duplicates_caught_total` by layer: api_key, broker_sequence, inbox, card_key.
    pub caught: [u64; 4],
}

impl HttpRun {
    /// No errors, no duplicate, no loss, and the metrics agree.
    pub fn is_correct(&self) -> bool {
        let resends_same_key = self.replayed;
        self.errors == 0
            && self.created == self.payments
            && self.created + self.replayed + self.already_applied == self.requests
            && self.ledger_cents == self.expected_cents
            && self.card_cents == self.expected_cents
            && self.metrics_applied == self.payments
            && self.caught
                == [
                    resends_same_key,
                    self.faults,
                    self.faults + self.already_applied,
                    self.faults,
                ]
    }
}

/// Sum the samples of one metric whose label set contains `filter`
/// (`filter` empty: the unlabelled sample).
pub fn metric_sum(text: &str, name: &str, filter: &str) -> u64 {
    text.lines()
        .filter(|l| {
            let rest = l.strip_prefix(name).unwrap_or("x");
            if filter.is_empty() {
                rest.starts_with(' ')
            } else {
                rest.starts_with('{') && l.contains(filter)
            }
        })
        .filter_map(|l| l.rsplit(' ').next()?.parse::<f64>().ok())
        .sum::<f64>() as u64
}

/// The amount of payment `n` (deterministic).
pub fn amount_of(n: u64) -> u64 {
    100 + (n * 37) % 900
}

/// Run the HTTP load test: `clients` x `per_client` distinct payments,
/// resends as described above, `faults` of each fault armed first.
pub fn http_run(clients: usize, per_client: usize, faults: u32) -> std::io::Result<HttpRun> {
    let svc = Arc::new(Service::new(4, 2));
    let server = Server::start("127.0.0.1:0", svc.clone().handler())?;
    let addr = server.local_addr();
    let admin = format!(
        "/admin/faults?lose_ack={faults}&card_timeout={faults}&crash_before_commit={faults}"
    );
    for target in ["/admin/failover?partition=1", admin.as_str()] {
        let (s, _, b) = send(addr, "POST", target, &[], "")?;
        if s != 200 {
            return Err(std::io::Error::other(format!("{target}: {s} {b}")));
        }
    }
    let hist = Arc::new(Histogram::fine_us());
    let started = Instant::now();
    let handles: Vec<_> = (0..clients)
        .map(|c| {
            let hist = hist.clone();
            thread::spawn(move || {
                // created, replayed, already_applied, errors, requests
                let mut counts = [0u64; 5];
                let mut post = |body: &str, key: &str| {
                    let t0 = Instant::now();
                    let r = send(addr, "POST", "/payments", &[("Idempotency-Key", key)], body);
                    hist.observe(t0.elapsed().as_micros() as u64);
                    counts[4] += 1;
                    match r {
                        Ok((201, _, _)) => counts[0] += 1,
                        Ok((200, h, _))
                            if h.iter()
                                .any(|(k, v)| k == "idempotent-replayed" && v == "true") =>
                        {
                            counts[1] += 1
                        }
                        Ok((200, _, b)) if b.contains("\"already_applied\"") => counts[2] += 1,
                        _ => counts[3] += 1,
                    }
                };
                for i in 0..per_client {
                    let n = (c * per_client + i) as u64;
                    let id = format!("lt-{n}");
                    let body = format!(
                        "{{\"payment_id\":\"{id}\",\"account\":\"acct-{}\",\"amount_cents\":{}}}",
                        n % 97,
                        amount_of(n)
                    );
                    post(&body, &id);
                    if i % 10 == 9 {
                        post(&body, &id);
                    }
                    if i % 25 == 24 {
                        post(&body, &format!("{id}-other-device"));
                    }
                }
                counts
            })
        })
        .collect();
    let mut totals = [0u64; 5];
    for h in handles {
        let c = h
            .join()
            .map_err(|_| std::io::Error::other("client panicked"))?;
        for i in 0..5 {
            totals[i] += c[i];
        }
    }
    let elapsed = started.elapsed();
    let (_, _, text) = send(addr, "GET", "/metrics", &[], "")?;
    server.shutdown();
    let payments = (clients * per_client) as u64;
    let (p50, p95, p99) = hist.percentiles();
    let layer = |l: &str| {
        metric_sum(
            &text,
            "eos_duplicates_caught_total",
            &format!("layer=\"{l}\""),
        )
    };
    Ok(HttpRun {
        requests: totals[4],
        payments,
        created: totals[0],
        replayed: totals[1],
        already_applied: totals[2],
        errors: totals[3],
        faults: faults as u64,
        elapsed_ms: elapsed.as_millis() as u64,
        req_per_s: (totals[4] as f64 / elapsed.as_secs_f64().max(1e-9)) as u64,
        p50_us: p50,
        p95_us: p95,
        p99_us: p99,
        expected_cents: (0..payments).map(amount_of).sum(),
        ledger_cents: metric_sum(&text, "eos_ledger_total_cents", ""),
        card_cents: metric_sum(&text, "eos_card_charged_cents", ""),
        metrics_applied: metric_sum(&text, "eos_ledger_applied_total", ""),
        caught: [
            layer("api_key"),
            layer("broker_sequence"),
            layer("inbox"),
            layer("card_key"),
        ],
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn metric_helper_parses_prometheus_text() {
        let t = "x_total{layer=\"a\"} 3\nx_total{layer=\"b\"} 4\nx_total 9\nx_total_other 5\n";
        assert_eq!(metric_sum(t, "x_total", "layer=\"b\""), 4);
        assert_eq!(metric_sum(t, "x_total", ""), 9);
    }

    #[test]
    fn a_small_http_run_is_correct() {
        let r = http_run(4, 50, 3).unwrap();
        assert!(r.is_correct(), "{r:?}");
        assert_eq!(r.payments, 200);
        assert_eq!(r.replayed, 20);
        assert_eq!(r.already_applied, 8);
    }
}
