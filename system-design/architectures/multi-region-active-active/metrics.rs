//! Observability: counters, gauges, a latency histogram with p50/p95/p99,
//! Prometheus text output and structured (JSON) log lines.
//!
//! The geo service exports requests by operation, serving region and
//! outcome (so availability per region is one PromQL ratio), whether a
//! request was served locally or crossed a region, replication messages
//! sent and dropped, the replication backlog and lag per link, conflicts
//! resolved, health-check state, and request latency as histograms (local
//! and cross-region), so p99 can be read and alerted on.
//!
//! Everything here is lock-free (atomics) except the labelled families,
//! which take a short mutex. Nothing reads the wall clock: callers pass the
//! values in, so the simulation in [`crate::sim`] can feed virtual
//! latencies into the same [`Histogram`] the HTTP service uses.
//!
//! (Copied from the databases/cap-consistency-levels lesson, which took it
//! from the caching-layers/multi-level-cache, bulkhead and
//! unique-id-generator lessons.)
//!
//! Author: Animesh Kumar Dubey

use crate::http::json_string;
use std::collections::{BTreeMap, VecDeque};
use std::fmt::Write as _;
use std::sync::atomic::{AtomicI64, AtomicU64, Ordering};
use std::sync::Mutex;

/// A number that only goes up.
#[derive(Debug, Default)]
pub struct Counter(AtomicU64);

impl Counter {
    /// Add one.
    pub fn inc(&self) {
        self.add(1);
    }
    /// Add `n`.
    pub fn add(&self, n: u64) {
        self.0.fetch_add(n, Ordering::Relaxed);
    }
    /// The current value.
    pub fn get(&self) -> u64 {
        self.0.load(Ordering::Relaxed)
    }
}

/// A number that goes up and down (cached IDs, nodes up).
#[derive(Debug, Default)]
pub struct Gauge(AtomicI64);

impl Gauge {
    /// Set the value.
    pub fn set(&self, v: i64) {
        self.0.store(v, Ordering::Relaxed);
    }
    /// The current value.
    pub fn get(&self) -> i64 {
        self.0.load(Ordering::Relaxed)
    }
}

/// Counters keyed by label values, for example requests by
/// `(endpoint, status)`. Rendered in a stable (sorted) order.
#[derive(Debug)]
pub struct LabeledCounter {
    names: Vec<&'static str>,
    values: Mutex<BTreeMap<Vec<String>, u64>>,
}

impl LabeledCounter {
    /// A family with these label names.
    pub fn new(names: &[&'static str]) -> Self {
        LabeledCounter {
            names: names.to_vec(),
            values: Mutex::new(BTreeMap::new()),
        }
    }

    /// Add `n` to the series with these label values (same order as the names).
    pub fn add(&self, labels: &[&str], n: u64) {
        assert_eq!(labels.len(), self.names.len(), "label count");
        let key = labels.iter().map(|s| s.to_string()).collect();
        *self
            .values
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .entry(key)
            .or_insert(0) += n;
    }

    /// The value of one series (0 if never touched).
    pub fn get(&self, labels: &[&str]) -> u64 {
        let key: Vec<String> = labels.iter().map(|s| s.to_string()).collect();
        *self
            .values
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .get(&key)
            .unwrap_or(&0)
    }

    /// Sum over every series.
    pub fn total(&self) -> u64 {
        self.values
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .values()
            .sum()
    }

    /// Append the family in Prometheus text (HELP, TYPE, one line per series).
    pub fn render_into(&self, out: &mut String, name: &str, help: &str) {
        header(out, name, help, "counter");
        for (vals, v) in self.values.lock().unwrap_or_else(|p| p.into_inner()).iter() {
            let labels: Vec<String> = self
                .names
                .iter()
                .zip(vals)
                .map(|(k, v)| format!("{k}={}", json_string(v)))
                .collect();
            let _ = writeln!(out, "{name}{{{}}} {v}", labels.join(","));
        }
    }
}

/// Gauges keyed by label values, for example pool occupancy by
/// `(pool)`. Rendered in a stable (sorted) order.
#[derive(Debug)]
pub struct LabeledGauge {
    names: Vec<&'static str>,
    values: Mutex<BTreeMap<Vec<String>, i64>>,
}

impl LabeledGauge {
    /// A family with these label names.
    pub fn new(names: &[&'static str]) -> Self {
        LabeledGauge {
            names: names.to_vec(),
            values: Mutex::new(BTreeMap::new()),
        }
    }

    /// Set the series with these label values (same order as the names).
    pub fn set(&self, labels: &[&str], v: i64) {
        assert_eq!(labels.len(), self.names.len(), "label count");
        let key = labels.iter().map(|s| s.to_string()).collect();
        self.values
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .insert(key, v);
    }

    /// The value of one series (0 if never set).
    pub fn get(&self, labels: &[&str]) -> i64 {
        let key: Vec<String> = labels.iter().map(|s| s.to_string()).collect();
        *self
            .values
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .get(&key)
            .unwrap_or(&0)
    }

    /// Append the family in Prometheus text (HELP, TYPE, one line per series).
    pub fn render_into(&self, out: &mut String, name: &str, help: &str) {
        header(out, name, help, "gauge");
        for (vals, v) in self.values.lock().unwrap_or_else(|p| p.into_inner()).iter() {
            let labels: Vec<String> = self
                .names
                .iter()
                .zip(vals)
                .map(|(k, v)| format!("{k}={}", json_string(v)))
                .collect();
            let _ = writeln!(out, "{name}{{{}}} {v}", labels.join(","));
        }
    }
}

/// A histogram over fixed bucket bounds (integers, for example
/// microseconds). It answers quantiles by linear interpolation inside the
/// bucket that holds the rank, the same method as Prometheus's
/// `histogram_quantile`, clamped to the smallest and largest value seen.
#[derive(Debug)]
pub struct Histogram {
    bounds: Vec<u64>,
    counts: Vec<AtomicU64>, // bounds.len() + 1 (the last is +Inf)
    count: AtomicU64,
    sum: AtomicU64,
    min: AtomicU64,
    max: AtomicU64,
}

impl Histogram {
    /// A histogram with these upper bounds (inclusive, strictly increasing).
    pub fn new(bounds: Vec<u64>) -> Self {
        assert!(
            bounds.windows(2).all(|w| w[0] < w[1]),
            "bounds must increase"
        );
        let counts = (0..=bounds.len()).map(|_| AtomicU64::new(0)).collect();
        Histogram {
            bounds,
            counts,
            count: AtomicU64::new(0),
            sum: AtomicU64::new(0),
            min: AtomicU64::new(u64::MAX),
            max: AtomicU64::new(0),
        }
    }

    /// Bounds for request latency in microseconds: 1-2-5 steps from 10 us
    /// to 10 s (19 buckets, a normal size for a Prometheus histogram).
    pub fn latency_us() -> Self {
        let mut b = Vec::new();
        let mut decade = 10;
        while decade <= 10_000_000 {
            for m in [1, 2, 5] {
                if decade * m <= 10_000_000 {
                    b.push(decade * m);
                }
            }
            decade *= 10;
        }
        Histogram::new(b)
    }

    /// Finer bounds (ten per decade, 1 us to 100 s) for the load-test
    /// tables, where interpolation error should stay within a few percent.
    pub fn fine_us() -> Self {
        let steps = [10, 12, 15, 20, 25, 30, 40, 50, 60, 80];
        let mut b = Vec::new();
        let mut decade = 1u64;
        while decade <= 10_000_000 {
            for s in steps {
                b.push(decade * s / 10);
            }
            decade *= 10;
        }
        b.dedup();
        Histogram::new(b)
    }

    /// Record one value.
    pub fn observe(&self, v: u64) {
        let i = self.bounds.partition_point(|&b| b < v);
        self.counts[i].fetch_add(1, Ordering::Relaxed);
        self.count.fetch_add(1, Ordering::Relaxed);
        self.sum.fetch_add(v, Ordering::Relaxed);
        self.min.fetch_min(v, Ordering::Relaxed);
        self.max.fetch_max(v, Ordering::Relaxed);
    }

    /// Values recorded.
    pub fn count(&self) -> u64 {
        self.count.load(Ordering::Relaxed)
    }

    /// Sum of the values recorded.
    pub fn sum(&self) -> u64 {
        self.sum.load(Ordering::Relaxed)
    }

    /// Largest value recorded (0 when empty).
    pub fn max(&self) -> u64 {
        self.max.load(Ordering::Relaxed)
    }

    /// The `q` quantile (0.0 to 1.0), or 0 when empty.
    pub fn quantile(&self, q: f64) -> f64 {
        let n = self.count();
        if n == 0 {
            return 0.0;
        }
        let (lo, hi) = (self.min.load(Ordering::Relaxed) as f64, self.max() as f64);
        let rank = q.clamp(0.0, 1.0) * n as f64;
        let mut before = 0u64;
        for (i, c) in self.counts.iter().enumerate() {
            let c = c.load(Ordering::Relaxed);
            if c > 0 && (before + c) as f64 >= rank {
                let lower = if i == 0 {
                    0.0
                } else {
                    self.bounds[i - 1] as f64
                };
                let upper = if i < self.bounds.len() {
                    self.bounds[i] as f64
                } else {
                    hi
                };
                let v = lower + (upper - lower) * ((rank - before as f64) / c as f64);
                return v.clamp(lo, hi);
            }
            before += c;
        }
        hi
    }

    /// `p50`, `p95` and `p99`, rounded to whole units.
    pub fn percentiles(&self) -> (u64, u64, u64) {
        let r = |q| self.quantile(q).round() as u64;
        (r(0.50), r(0.95), r(0.99))
    }

    /// Prometheus text for this histogram. Values are divided by `scale`
    /// (1e6 turns microseconds into the seconds Prometheus expects).
    pub fn render(&self, out: &mut String, name: &str, help: &str, scale: f64) {
        header(out, name, help, "histogram");
        let mut cum = 0;
        for (i, b) in self.bounds.iter().enumerate() {
            cum += self.counts[i].load(Ordering::Relaxed);
            let _ = writeln!(out, "{name}_bucket{{le=\"{}\"}} {cum}", *b as f64 / scale);
        }
        let _ = writeln!(out, "{name}_bucket{{le=\"+Inf\"}} {}", self.count());
        let _ = writeln!(out, "{name}_sum {}", self.sum() as f64 / scale);
        let _ = writeln!(out, "{name}_count {}", self.count());
    }
}

/// Several histograms as one Prometheus family with one label (`scope` for
/// local and cross-region latency, say). Values are divided by `scale`.
pub fn render_histograms(
    out: &mut String,
    name: &str,
    help: &str,
    label: &str,
    items: &[(&str, &Histogram)],
    scale: f64,
) {
    header(out, name, help, "histogram");
    for (value, h) in items {
        let l = format!("{label}=\"{value}\"");
        let mut cum = 0;
        for (i, b) in h.bounds.iter().enumerate() {
            cum += h.counts[i].load(Ordering::Relaxed);
            let _ = writeln!(
                out,
                "{name}_bucket{{{l},le=\"{}\"}} {cum}",
                *b as f64 / scale
            );
        }
        let _ = writeln!(out, "{name}_bucket{{{l},le=\"+Inf\"}} {}", h.count());
        let _ = writeln!(out, "{name}_sum{{{l}}} {}", h.sum() as f64 / scale);
        let _ = writeln!(out, "{name}_count{{{l}}} {}", h.count());
    }
}

fn header(out: &mut String, name: &str, help: &str, kind: &str) {
    let _ = writeln!(out, "# HELP {name} {help}");
    let _ = writeln!(out, "# TYPE {name} {kind}");
}

/// Append a counter or gauge sample (with its HELP and TYPE lines).
pub fn render_scalar(out: &mut String, name: &str, help: &str, kind: &str, value: i64) {
    header(out, name, help, kind);
    let _ = writeln!(out, "{name} {value}");
}

/// One structured log line: a JSON object on one line, fields in the order
/// they were added. Every line the service writes carries the request id,
/// the client's location, the region that served it and the outcome, so one
/// request can be followed from the client to the region that answered it.
#[derive(Debug, Clone)]
pub struct LogLine(String);

impl LogLine {
    /// Start a line with a level (`info`, `warn`, `error`) and a message.
    pub fn new(ts_ms: u64, level: &str, msg: &str) -> Self {
        LogLine(format!(
            "{{\"ts_ms\":{ts_ms},\"level\":{},\"msg\":{}",
            json_string(level),
            json_string(msg)
        ))
    }
    /// Add a string field.
    pub fn str(mut self, key: &str, v: &str) -> Self {
        let _ = write!(self.0, ",{}:{}", json_string(key), json_string(v));
        self
    }
    /// Add a number field.
    pub fn num(mut self, key: &str, v: u64) -> Self {
        let _ = write!(self.0, ",{}:{v}", json_string(key));
        self
    }
    /// The finished JSON line.
    pub fn finish(self) -> String {
        self.0 + "}"
    }
}

/// The last `cap` log lines, kept in memory so tests (and a debug endpoint,
/// if you add one) can read them.
#[derive(Debug)]
pub struct LogBuffer {
    cap: usize,
    lines: Mutex<VecDeque<String>>,
}

impl LogBuffer {
    /// A buffer of at most `cap` lines.
    pub fn new(cap: usize) -> Self {
        LogBuffer {
            cap,
            lines: Mutex::new(VecDeque::new()),
        }
    }
    /// Keep a line (dropping the oldest when full).
    pub fn push(&self, line: String) {
        let mut l = self.lines.lock().unwrap_or_else(|p| p.into_inner());
        if l.len() == self.cap {
            l.pop_front();
        }
        l.push_back(line);
    }
    /// The lines kept, oldest first.
    pub fn lines(&self) -> Vec<String> {
        self.lines
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .iter()
            .cloned()
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn counters_gauges_and_labels() {
        let c = Counter::default();
        c.inc();
        c.add(4);
        assert_eq!(c.get(), 5);
        let g = Gauge::default();
        g.set(-3);
        assert_eq!(g.get(), -3);
        let l = LabeledCounter::new(&["endpoint", "status"]);
        l.add(&["call", "200"], 2);
        l.add(&["call", "503"], 1);
        l.add(&["call", "200"], 1);
        assert_eq!(
            (l.get(&["call", "200"]), l.get(&["x", "1"]), l.total()),
            (3, 0, 4)
        );
        let mut out = String::new();
        l.render_into(&mut out, "mlc_requests_total", "Requests.");
        assert!(out.contains("mlc_requests_total{endpoint=\"call\",status=\"200\"} 3\n"));
        assert!(out.contains("# TYPE mlc_requests_total counter\n"));
        let lg = LabeledGauge::new(&["pool"]);
        lg.set(&["dep_a"], 3);
        lg.set(&["dep_a"], 2);
        assert_eq!((lg.get(&["dep_a"]), lg.get(&["none"])), (2, 0));
        let mut out = String::new();
        lg.render_into(&mut out, "mlc_in_flight", "In flight.");
        assert!(out.contains("# TYPE mlc_in_flight gauge\nmlc_in_flight{pool=\"dep_a\"} 2\n"));
    }

    #[test]
    fn quantiles_interpolate_inside_a_bucket() {
        let h = Histogram::new(vec![10, 20, 30]);
        for v in 1..=100 {
            h.observe(if v <= 50 { 5 } else { 25 });
        }
        assert_eq!(h.count(), 100);
        // p50 is the top of the first bucket (10), though every value in it
        // is 5: a histogram is only as exact as its bucket bounds.
        assert_eq!(h.quantile(0.5), 10.0);
        // p99: rank 99, bucket (20, 30] holds ranks 51..100 -> 20 + 10 * 49/50, clamped to 25.
        assert_eq!(h.quantile(0.99), 25.0);
        let empty = Histogram::latency_us();
        assert_eq!(empty.quantile(0.99), 0.0);
    }

    #[test]
    fn fine_histogram_is_within_a_few_percent() {
        let h = Histogram::fine_us();
        for v in 1..=10_000u64 {
            h.observe(v);
        }
        let (p50, p95, p99) = h.percentiles();
        for (got, want) in [(p50, 5_000.0), (p95, 9_500.0), (p99, 9_900.0)] {
            let err = (got as f64 - want).abs() / want;
            assert!(err < 0.05, "{got} vs {want}");
        }
        assert_eq!((h.max(), h.sum()), (10_000, 50_005_000));
    }

    #[test]
    fn prometheus_histogram_text() {
        let h = Histogram::latency_us();
        h.observe(15); // 15 us
        h.observe(3_000); // 3 ms
        let mut out = String::new();
        h.render(&mut out, "mlc_request_duration_seconds", "Latency.", 1e6);
        assert!(out.contains("# TYPE mlc_request_duration_seconds histogram\n"));
        assert!(out.contains("mlc_request_duration_seconds_bucket{le=\"0.00001\"} 0\n"));
        assert!(out.contains("mlc_request_duration_seconds_bucket{le=\"0.00002\"} 1\n"));
        assert!(out.contains("mlc_request_duration_seconds_bucket{le=\"0.005\"} 2\n"));
        assert!(out.contains("mlc_request_duration_seconds_bucket{le=\"+Inf\"} 2\n"));
        assert!(out.contains("mlc_request_duration_seconds_sum 0.003015\n"));
        assert!(out.contains("mlc_request_duration_seconds_count 2\n"));
        let mut s = String::new();
        render_scalar(&mut s, "mlc_up", "Up.", "gauge", 1);
        assert_eq!(s, "# HELP mlc_up Up.\n# TYPE mlc_up gauge\nmlc_up 1\n");
    }

    #[test]
    fn log_lines_are_json_and_the_buffer_is_bounded() {
        let line = LogLine::new(7, "info", "request")
            .str("request_id", "req-1")
            .num("status", 200)
            .finish();
        assert_eq!(
            line,
            "{\"ts_ms\":7,\"level\":\"info\",\"msg\":\"request\",\"request_id\":\"req-1\",\"status\":200}"
        );
        let b = LogBuffer::new(2);
        for i in 0..3 {
            b.push(i.to_string());
        }
        assert_eq!(b.lines(), vec!["1", "2"]);
    }
}
