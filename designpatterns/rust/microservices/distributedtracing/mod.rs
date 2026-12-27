//! # Distributed tracing
//!
//! Follow one request through many services. Every unit of work is a
//! **span** (trace id, span id, parent id, name, service, start and end time,
//! attributes, status). All spans of one request share a **trace id** and
//! each span points at its parent, so the spans form a tree. Services pass
//! their position in that tree to each other in the W3C `traceparent` header:
//! `00-<32 hex trace id>-<16 hex span id>-<2 hex flags>`.
//!
//! Finished spans are exported to a [`SpanCollector`]; [`build_trace`] puts
//! one trace back together as a [`TraceTree`], with durations and the
//! critical path (the chain of calls that finished last).
//!
//! Time comes from an injected [`Clock`] (integer milliseconds) and ids from
//! an injected [`IdGenerator`], so every test is deterministic. Behaviour
//! matches `designpatterns/fixtures/regression/distributedtracing.json`; the
//! exact rules are in `designpatterns/contracts/microservices_observability.md`.
//!
//! Tracers, collectors and id generators are shared by many spans, so they
//! use `Rc` plus interior mutability (`Cell`, `RefCell`): everything here is
//! single-threaded, like the rest of the in-process microservice lessons.
//!
//! ```
//! use std::cell::Cell;
//! use std::collections::BTreeMap;
//! use std::rc::Rc;
//! use designpatterns::microservices::distributedtracing::*;
//!
//! let now = Rc::new(Cell::new(0u64));
//! let clock: Clock = { let now = now.clone(); Rc::new(move || now.get()) };
//! let collector = Rc::new(SpanCollector::new());
//! let ids: Rc<dyn IdGenerator> = Rc::new(SequentialIdGenerator::new());
//! let gateway = Tracer::new("gateway", clock.clone(), ids.clone(), collector.clone());
//! let orders = Tracer::new("orders", clock, ids, collector.clone());
//!
//! let mut root = gateway.start_span("GET /checkout", None);
//! let mut headers = BTreeMap::new();
//! inject(root.context(), &mut headers); // sent with the HTTP call
//! let mut child = orders.start_span_from_headers("POST /orders", &headers);
//! now.set(30);
//! child.end().unwrap();
//! now.set(32);
//! root.end().unwrap();
//!
//! let tree = build_trace(&collector.trace(root.trace_id())).unwrap();
//! assert_eq!(tree.render(), vec!["gateway:GET /checkout 32ms", "  orders:POST /orders 30ms"]);
//! ```
//!
//! Author: Animesh Kumar Dubey

use std::cell::{Cell, RefCell};
use std::collections::{BTreeMap, BTreeSet, HashMap};
use std::fmt;
use std::rc::Rc;

/// Name of the W3C trace-context header (compared case-insensitively).
pub const TRACEPARENT_HEADER: &str = "traceparent";

/// Returns the current time in milliseconds.
pub type Clock = Rc<dyn Fn() -> u64>;

/// The outcome of a span. A new span is [`SpanStatus::Unset`].
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SpanStatus {
    /// Nobody decided yet.
    Unset,
    /// The work succeeded.
    Ok,
    /// The work failed.
    Error,
}

impl SpanStatus {
    /// Upper-case name used in the fixtures: `UNSET`, `OK`, `ERROR`.
    pub fn as_str(self) -> &'static str {
        match self {
            SpanStatus::Unset => "UNSET",
            SpanStatus::Ok => "OK",
            SpanStatus::Error => "ERROR",
        }
    }

    /// Parses `UNSET`, `OK` or `ERROR` (exact case).
    pub fn parse(text: &str) -> Result<SpanStatus, TraceError> {
        match text {
            "UNSET" => Ok(SpanStatus::Unset),
            "OK" => Ok(SpanStatus::Ok),
            "ERROR" => Ok(SpanStatus::Error),
            other => Err(TraceError::UnknownStatus(other.to_string())),
        }
    }
}

impl fmt::Display for SpanStatus {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// Everything that can go wrong in this module.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TraceError {
    /// A finished span was changed or ended again (the span's name).
    SpanEnded(String),
    /// A status other than `UNSET`, `OK`, `ERROR`.
    UnknownStatus(String),
    /// [`build_trace`] got no spans.
    EmptyTrace,
    /// [`build_trace`] got spans of more than one trace.
    MixedTraces,
    /// [`build_trace`] got two spans with the same id.
    DuplicateSpanId(String),
    /// Some spans point at each other in a loop and are unreachable from a root.
    Cycle,
}

impl fmt::Display for TraceError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            TraceError::SpanEnded(name) => write!(f, "span {name:?} already ended"),
            TraceError::UnknownStatus(s) => write!(f, "unknown span status {s:?}"),
            TraceError::EmptyTrace => f.write_str("no spans"),
            TraceError::MixedTraces => f.write_str("spans belong to more than one trace"),
            TraceError::DuplicateSpanId(id) => write!(f, "duplicate span id {id}"),
            TraceError::Cycle => f.write_str("cycle in parent ids"),
        }
    }
}

impl std::error::Error for TraceError {}

/// The part of a span that crosses process boundaries.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SpanContext {
    /// 32 lower-case hex characters.
    pub trace_id: String,
    /// 16 lower-case hex characters.
    pub span_id: String,
    /// Whether spans of this trace are recorded.
    pub sampled: bool,
}

/// Source of trace and span ids: random in production, sequential in tests.
pub trait IdGenerator {
    /// 32 lower-case hex characters, not all zero.
    fn next_trace_id(&self) -> String;
    /// 16 lower-case hex characters, not all zero.
    fn next_span_id(&self) -> String;
}

/// Deterministic ids: trace ids 1, 2, ... as 32 hex digits and span ids
/// 1, 2, ... as 16, from two independent counters. Starting at 1 matters: an
/// all-zero id is invalid in `traceparent`.
#[derive(Debug, Default)]
pub struct SequentialIdGenerator {
    traces: Cell<u128>,
    spans: Cell<u64>,
}

impl SequentialIdGenerator {
    /// Both counters at zero; the first ids are 1.
    pub fn new() -> Self {
        Self::default()
    }
}

impl IdGenerator for SequentialIdGenerator {
    fn next_trace_id(&self) -> String {
        self.traces.set(self.traces.get() + 1);
        format!("{:032x}", self.traces.get())
    }

    fn next_span_id(&self) -> String {
        self.spans.set(self.spans.get() + 1);
        format!("{:016x}", self.spans.get())
    }
}

/// A finished span: what a collector stores.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SpanData {
    /// The trace it belongs to.
    pub trace_id: String,
    /// Its own id.
    pub span_id: String,
    /// The parent's span id; `None` for a root.
    pub parent_id: Option<String>,
    /// Operation name, e.g. `POST /orders`.
    pub name: String,
    /// The service that did the work.
    pub service: String,
    /// Start time in milliseconds.
    pub start_ms: u64,
    /// End time in milliseconds.
    pub end_ms: u64,
    /// Outcome.
    pub status: SpanStatus,
    /// Key/value annotations, sorted by key.
    pub attributes: BTreeMap<String, String>,
}

impl SpanData {
    /// End minus start, in milliseconds.
    pub fn duration_ms(&self) -> u64 {
        self.end_ms - self.start_ms
    }
}

/// In-memory stand-in for a tracing back end (Jaeger, Zipkin, Tempo...).
#[derive(Debug, Default)]
pub struct SpanCollector {
    spans: RefCell<Vec<SpanData>>,
}

impl SpanCollector {
    /// An empty collector.
    pub fn new() -> Self {
        Self::default()
    }

    /// Receives one finished span.
    pub fn export(&self, span: SpanData) {
        self.spans.borrow_mut().push(span);
    }

    /// Every span received, in arrival order (children usually end first).
    pub fn spans(&self) -> Vec<SpanData> {
        self.spans.borrow().clone()
    }

    /// The spans of one trace, in arrival order.
    pub fn trace(&self, trace_id: &str) -> Vec<SpanData> {
        self.spans
            .borrow()
            .iter()
            .filter(|s| s.trace_id == trace_id)
            .cloned()
            .collect()
    }

    /// Distinct trace ids in the order they were first seen.
    pub fn trace_ids(&self) -> Vec<String> {
        let mut out: Vec<String> = Vec::new();
        for s in self.spans.borrow().iter() {
            if !out.contains(&s.trace_id) {
                out.push(s.trace_id.clone());
            }
        }
        out
    }
}

/// A span in progress. Create it with [`Tracer::start_span`].
pub struct Span {
    context: SpanContext,
    parent_id: Option<String>,
    name: String,
    service: String,
    clock: Clock,
    collector: Rc<SpanCollector>,
    start_ms: u64,
    ended: bool,
    status: SpanStatus,
    attributes: BTreeMap<String, String>,
}

impl fmt::Debug for Span {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Span")
            .field("context", &self.context)
            .field("parent_id", &self.parent_id)
            .field("name", &self.name)
            .field("ended", &self.ended)
            .finish()
    }
}

impl Span {
    /// What to propagate to a child or to another service.
    pub fn context(&self) -> &SpanContext {
        &self.context
    }

    /// The trace this span belongs to.
    pub fn trace_id(&self) -> &str {
        &self.context.trace_id
    }

    /// This span's own id.
    pub fn span_id(&self) -> &str {
        &self.context.span_id
    }

    /// The parent's span id, `None` for a root.
    pub fn parent_id(&self) -> Option<&str> {
        self.parent_id.as_deref()
    }

    /// The operation name.
    pub fn name(&self) -> &str {
        &self.name
    }

    /// The current status.
    pub fn status(&self) -> SpanStatus {
        self.status
    }

    fn check_open(&self) -> Result<(), TraceError> {
        if self.ended {
            Err(TraceError::SpanEnded(self.name.clone()))
        } else {
            Ok(())
        }
    }

    /// Attaches `key=value`, replacing an earlier value. Fails once ended.
    pub fn set_attribute(&mut self, key: &str, value: &str) -> Result<(), TraceError> {
        self.check_open()?;
        self.attributes.insert(key.to_string(), value.to_string());
        Ok(())
    }

    /// Sets the status. Fails once ended. (An unknown status name is
    /// rejected earlier, by [`SpanStatus::parse`].)
    pub fn set_status(&mut self, status: SpanStatus) -> Result<(), TraceError> {
        self.check_open()?;
        self.status = status;
        Ok(())
    }

    /// Finishes the span and exports it, unless the trace is not sampled.
    ///
    /// An unsampled span still exists and still propagates its context, so
    /// downstream services make the same decision; it is just never stored.
    /// Ending twice is an error. A span dropped without `end()` is never
    /// exported: that is how a forgotten `end()` on an error path shows up
    /// as a hole in the trace.
    pub fn end(&mut self) -> Result<SpanData, TraceError> {
        self.check_open()?;
        self.ended = true;
        let data = SpanData {
            trace_id: self.context.trace_id.clone(),
            span_id: self.context.span_id.clone(),
            parent_id: self.parent_id.clone(),
            name: self.name.clone(),
            service: self.service.clone(),
            start_ms: self.start_ms,
            end_ms: (self.clock)(),
            status: self.status,
            attributes: self.attributes.clone(),
        };
        if self.context.sampled {
            self.collector.export(data.clone());
        }
        Ok(data)
    }
}

/// Starts spans for one service.
#[derive(Clone)]
pub struct Tracer {
    service: String,
    clock: Clock,
    ids: Rc<dyn IdGenerator>,
    collector: Rc<SpanCollector>,
}

impl fmt::Debug for Tracer {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Tracer")
            .field("service", &self.service)
            .finish()
    }
}

impl Tracer {
    /// A tracer for `service`; `clock` returns milliseconds.
    pub fn new(
        service: &str,
        clock: Clock,
        ids: Rc<dyn IdGenerator>,
        collector: Rc<SpanCollector>,
    ) -> Self {
        Tracer {
            service: service.to_string(),
            clock,
            ids,
            collector,
        }
    }

    /// The service name.
    pub fn service(&self) -> &str {
        &self.service
    }

    /// Starts a child of `parent`, or the root of a new trace when `parent`
    /// is `None`. For a new trace the trace id is drawn before the span id.
    pub fn start_span(&self, name: &str, parent: Option<&SpanContext>) -> Span {
        let (trace_id, parent_id, sampled) = match parent {
            None => (self.ids.next_trace_id(), None, true),
            Some(p) => (p.trace_id.clone(), Some(p.span_id.clone()), p.sampled),
        };
        Span {
            context: SpanContext {
                trace_id,
                span_id: self.ids.next_span_id(),
                sampled,
            },
            parent_id,
            name: name.to_string(),
            service: self.service.clone(),
            clock: self.clock.clone(),
            collector: self.collector.clone(),
            start_ms: (self.clock)(),
            ended: false,
            status: SpanStatus::Unset,
            attributes: BTreeMap::new(),
        }
    }

    /// Continues the trace in `headers`; a missing or invalid header starts a
    /// new trace. Never fails: a broken caller must not break this service.
    pub fn start_span_from_headers(&self, name: &str, headers: &BTreeMap<String, String>) -> Span {
        self.start_span(name, extract(headers).as_ref())
    }
}

/// `00-<trace id>-<span id>-<flags>`, flags `01` when sampled, else `00`.
pub fn format_traceparent(ctx: &SpanContext) -> String {
    let flags = if ctx.sampled { "01" } else { "00" };
    format!("00-{}-{}-{flags}", ctx.trace_id, ctx.span_id)
}

fn is_lower_hex(s: &str) -> bool {
    s.bytes()
        .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

/// Parses a version-00 header; `None` when it is invalid in any way.
///
/// Strict on purpose: upper-case hex, all-zero ids and unknown versions are
/// rejected, so a garbled header starts a fresh trace instead of gluing
/// unrelated requests together.
pub fn parse_traceparent(text: &str) -> Option<SpanContext> {
    if text.len() != 55 {
        return None;
    }
    let parts: Vec<&str> = text.split('-').collect();
    let lengths: Vec<usize> = parts.iter().map(|p| p.len()).collect();
    if lengths != [2, 32, 16, 2] || !parts.iter().all(|p| is_lower_hex(p)) {
        return None;
    }
    if parts[0] != "00"
        || parts[1].bytes().all(|b| b == b'0')
        || parts[2].bytes().all(|b| b == b'0')
    {
        return None;
    }
    let flags = u8::from_str_radix(parts[3], 16).ok()?;
    Some(SpanContext {
        trace_id: parts[1].to_string(),
        span_id: parts[2].to_string(),
        sampled: flags & 1 == 1,
    })
}

/// Writes `traceparent` into `headers`, removing differently-cased copies so
/// the receiver sees exactly one.
pub fn inject(ctx: &SpanContext, headers: &mut BTreeMap<String, String>) {
    headers.retain(|k, _| !k.eq_ignore_ascii_case(TRACEPARENT_HEADER));
    headers.insert(TRACEPARENT_HEADER.to_string(), format_traceparent(ctx));
}

/// Reads `traceparent` (the header name is case-insensitive).
pub fn extract(headers: &BTreeMap<String, String>) -> Option<SpanContext> {
    headers
        .iter()
        .find(|(k, _)| k.eq_ignore_ascii_case(TRACEPARENT_HEADER))
        .and_then(|(_, v)| parse_traceparent(v))
}

/// One span in a rebuilt trace, with its children in start order.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TraceNode {
    /// The span.
    pub span: SpanData,
    /// Children ordered by start time, then span id.
    pub children: Vec<TraceNode>,
}

impl TraceNode {
    /// The span's duration.
    pub fn duration_ms(&self) -> u64 {
        self.span.duration_ms()
    }
}

/// A trace rebuilt from its spans. Build it with [`build_trace`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TraceTree {
    roots: Vec<TraceNode>,
}

impl TraceTree {
    /// Top-level nodes: the real root plus any orphans, in start order.
    pub fn roots(&self) -> &[TraceNode] {
        &self.roots
    }

    /// A text waterfall, pre-order: `service:name 12ms`, two spaces per
    /// level, plus ` ERROR` for a failed span.
    pub fn render(&self) -> Vec<String> {
        fn walk(node: &TraceNode, depth: usize, lines: &mut Vec<String>) {
            let suffix = if node.span.status == SpanStatus::Error {
                " ERROR"
            } else {
                ""
            };
            lines.push(format!(
                "{}{}:{} {}ms{suffix}",
                "  ".repeat(depth),
                node.span.service,
                node.span.name,
                node.duration_ms()
            ));
            for child in &node.children {
                walk(child, depth + 1, lines);
            }
        }
        let mut lines = Vec::new();
        for root in &self.roots {
            walk(root, 0, &mut lines);
        }
        lines
    }

    /// From the first root, follows the child that finished last until a
    /// leaf. Of children that ran at the same time, that is the one the parent
    /// waited for. Children that ran one after another all took their share,
    /// and this simple path names only the last. Ties keep the earlier child.
    pub fn critical_path(&self) -> Vec<&TraceNode> {
        let mut node = &self.roots[0]; // build_trace guarantees at least one root
        let mut path = vec![node];
        while let Some(first) = node.children.first() {
            let mut best = first;
            for child in &node.children[1..] {
                if child.span.end_ms > best.span.end_ms {
                    best = child;
                }
            }
            path.push(best);
            node = best;
        }
        path
    }
}

/// Start time first; the span id makes the order total so every language agrees.
fn sort_by_start(spans: &mut [&SpanData]) {
    spans.sort_by(|a, b| {
        a.start_ms
            .cmp(&b.start_ms)
            .then_with(|| a.span_id.cmp(&b.span_id))
    });
}

/// Rebuilds the tree of one trace.
///
/// A span whose parent is missing from `spans` becomes an extra root (its
/// parent's service may simply not have reported yet).
///
/// # Errors
/// [`TraceError::EmptyTrace`], [`TraceError::MixedTraces`],
/// [`TraceError::DuplicateSpanId`] or [`TraceError::Cycle`].
pub fn build_trace(spans: &[SpanData]) -> Result<TraceTree, TraceError> {
    let first = spans.first().ok_or(TraceError::EmptyTrace)?;
    if spans.iter().any(|s| s.trace_id != first.trace_id) {
        return Err(TraceError::MixedTraces);
    }
    let mut ids = BTreeSet::new();
    for s in spans {
        if !ids.insert(s.span_id.as_str()) {
            return Err(TraceError::DuplicateSpanId(s.span_id.clone()));
        }
    }
    let mut children: HashMap<&str, Vec<&SpanData>> = HashMap::new();
    let mut roots = Vec::new();
    for s in spans {
        match s.parent_id.as_deref() {
            Some(p) if ids.contains(p) => children.entry(p).or_default().push(s),
            _ => roots.push(s),
        }
    }
    fn node(
        span: &SpanData,
        children: &HashMap<&str, Vec<&SpanData>>,
        reached: &mut usize,
    ) -> TraceNode {
        *reached += 1;
        let mut kids = children
            .get(span.span_id.as_str())
            .cloned()
            .unwrap_or_default();
        sort_by_start(&mut kids);
        TraceNode {
            span: span.clone(),
            children: kids
                .into_iter()
                .map(|k| node(k, children, reached))
                .collect(),
        }
    }
    sort_by_start(&mut roots);
    let mut reached = 0;
    let roots: Vec<TraceNode> = roots
        .into_iter()
        .map(|r| node(r, &children, &mut reached))
        .collect();
    if reached != spans.len() {
        // Every unreached span has a parent inside the set: they point at
        // each other in a loop.
        return Err(TraceError::Cycle);
    }
    Ok(TraceTree { roots })
}

#[cfg(test)]
mod tests {
    use super::*;

    const TRACE: &str = "4bf92f3577b34da6a3ce929d0e0e4736";
    const SPAN: &str = "00f067aa0ba902b7";

    struct World {
        now: Rc<Cell<u64>>,
        collector: Rc<SpanCollector>,
        tracer: Tracer,
    }

    fn world() -> World {
        let now = Rc::new(Cell::new(0));
        let clock: Clock = {
            let now = now.clone();
            Rc::new(move || now.get())
        };
        let collector = Rc::new(SpanCollector::new());
        let tracer = Tracer::new(
            "gateway",
            clock,
            Rc::new(SequentialIdGenerator::new()),
            collector.clone(),
        );
        World {
            now,
            collector,
            tracer,
        }
    }

    fn headers(value: &str) -> BTreeMap<String, String> {
        BTreeMap::from([(TRACEPARENT_HEADER.to_string(), value.to_string())])
    }

    #[test]
    fn sequential_ids_have_w3c_lengths_and_start_at_one() {
        let ids = SequentialIdGenerator::new();
        assert_eq!(ids.next_trace_id(), format!("{}1", "0".repeat(31)));
        assert_eq!(ids.next_span_id(), format!("{}1", "0".repeat(15)));
        assert_eq!(ids.next_span_id(), format!("{}2", "0".repeat(15)));
    }

    #[test]
    fn root_span_starts_a_new_sampled_trace() {
        let w = world();
        w.now.set(7);
        let mut root = w.tracer.start_span("GET /checkout", None);
        assert_eq!(root.parent_id(), None);
        assert!(root.context().sampled);
        let data = root.end().unwrap();
        assert_eq!(
            (data.start_ms, data.status, data.service.as_str()),
            (7, SpanStatus::Unset, "gateway")
        );
    }

    #[test]
    fn child_span_joins_the_parent_trace() {
        let w = world();
        let root = w.tracer.start_span("root", None);
        let child = w.tracer.start_span("child", Some(root.context()));
        assert_eq!(child.trace_id(), root.trace_id());
        assert_eq!(child.parent_id(), Some(root.span_id()));
        assert_ne!(child.span_id(), root.span_id());
    }

    #[test]
    fn end_exports_a_copy_with_duration() {
        let w = world();
        let mut s = w.tracer.start_span("work", None);
        s.set_attribute("k", "v1").unwrap();
        s.set_attribute("k", "v2").unwrap();
        s.set_status(SpanStatus::Ok).unwrap();
        w.now.set(25);
        let data = s.end().unwrap();
        assert_eq!(data.duration_ms(), 25);
        assert_eq!(data.attributes["k"], "v2");
        assert_eq!(w.collector.spans(), vec![data]);
    }

    #[test]
    fn ended_span_rejects_changes_and_second_end() {
        let w = world();
        let mut s = w.tracer.start_span("work", None);
        s.end().unwrap();
        assert_eq!(
            s.set_attribute("k", "v"),
            Err(TraceError::SpanEnded("work".into()))
        );
        assert!(s.set_status(SpanStatus::Error).is_err());
        assert!(s.end().is_err());
        assert_eq!(w.collector.spans().len(), 1);
    }

    #[test]
    fn unknown_status_is_rejected() {
        assert_eq!(
            SpanStatus::parse("BROKEN"),
            Err(TraceError::UnknownStatus("BROKEN".into()))
        );
        assert_eq!(
            SpanStatus::parse("ok"),
            Err(TraceError::UnknownStatus("ok".into()))
        );
        assert_eq!(SpanStatus::parse("ERROR"), Ok(SpanStatus::Error));
    }

    #[test]
    fn unsampled_span_propagates_but_is_not_exported() {
        let w = world();
        let mut incoming = w
            .tracer
            .start_span_from_headers("in", &headers(&format!("00-{TRACE}-{SPAN}-00")));
        let mut out = w.tracer.start_span("out", Some(incoming.context()));
        assert!(!out.context().sampled);
        assert_eq!(out.trace_id(), TRACE);
        out.end().unwrap();
        incoming.end().unwrap();
        assert!(w.collector.spans().is_empty());
    }

    #[test]
    fn parse_traceparent_accepts_only_strict_version_00() {
        let valid = format!("00-{TRACE}-{SPAN}-01");
        assert!(parse_traceparent(&valid).is_some());
        for bad in [
            format!("00-{}-{SPAN}-01", TRACE.to_uppercase()),
            format!("00-{}-{SPAN}-01", "0".repeat(32)),
            format!("00-{TRACE}-{}-01", "0".repeat(16)),
            format!("01-{TRACE}-{SPAN}-01"),
            format!("ff-{TRACE}-{SPAN}-01"),
            format!("00-{TRACE}-{SPAN}-01-x"),
            format!(" 00-{TRACE}-{SPAN}-01"),
            format!("00-{TRACE}-{SPAN}-0g"),
            format!("00_{TRACE}_{SPAN}_01"),
            String::new(),
            // 55 bytes but not 55 characters: must not panic on a char boundary.
            format!("00-{}é-{SPAN}-01", &TRACE[..30]),
        ] {
            assert_eq!(parse_traceparent(&bad), None, "{bad}");
        }
    }

    #[test]
    fn format_and_parse_round_trip_and_drop_other_flag_bits() {
        let ctx = parse_traceparent(&format!("00-{TRACE}-{SPAN}-03")).unwrap();
        assert!(ctx.sampled);
        assert_eq!(format_traceparent(&ctx), format!("00-{TRACE}-{SPAN}-01"));
    }

    #[test]
    fn inject_replaces_other_cased_header_and_extract_ignores_case() {
        let ctx = SpanContext {
            trace_id: TRACE.into(),
            span_id: SPAN.into(),
            sampled: true,
        };
        let mut h = BTreeMap::from([
            ("TraceParent".to_string(), "stale".to_string()),
            ("accept".into(), "*/*".into()),
        ]);
        inject(&ctx, &mut h);
        assert_eq!(h.len(), 2);
        assert_eq!(h["traceparent"], format!("00-{TRACE}-{SPAN}-01"));
        let upper = BTreeMap::from([("TRACEPARENT".to_string(), h["traceparent"].clone())]);
        assert_eq!(extract(&upper), Some(ctx));
        assert_eq!(extract(&BTreeMap::new()), None);
    }

    #[test]
    fn start_span_from_headers_continues_or_restarts() {
        let w = world();
        let cont = w
            .tracer
            .start_span_from_headers("a", &headers(&format!("00-{TRACE}-{SPAN}-01")));
        assert_eq!((cont.trace_id(), cont.parent_id()), (TRACE, Some(SPAN)));
        for h in [BTreeMap::new(), headers("garbage")] {
            let fresh = w.tracer.start_span_from_headers("b", &h);
            assert_eq!(fresh.parent_id(), None);
            assert_ne!(fresh.trace_id(), TRACE);
        }
    }

    fn sd(
        id: &str,
        parent: Option<&str>,
        name: &str,
        start: u64,
        end: u64,
        status: SpanStatus,
    ) -> SpanData {
        SpanData {
            trace_id: TRACE.into(),
            span_id: id.into(),
            parent_id: parent.map(str::to_string),
            name: name.into(),
            service: "svc".into(),
            start_ms: start,
            end_ms: end,
            status,
            attributes: BTreeMap::new(),
        }
    }

    #[test]
    fn build_trace_nests_children_in_start_order_and_marks_errors() {
        let tree = build_trace(&[
            sd("c", Some("a"), "late", 10, 20, SpanStatus::Ok),
            sd("a", None, "root", 0, 30, SpanStatus::Ok),
            sd("b", Some("a"), "early", 5, 25, SpanStatus::Error),
            sd("d", Some("b"), "leaf", 6, 7, SpanStatus::Unset),
        ])
        .unwrap();
        assert_eq!(
            tree.render(),
            vec![
                "svc:root 30ms",
                "  svc:early 20ms ERROR",
                "    svc:leaf 1ms",
                "  svc:late 10ms"
            ]
        );
        let names: Vec<&str> = tree
            .critical_path()
            .iter()
            .map(|n| n.span.name.as_str())
            .collect();
        assert_eq!(names, vec!["root", "early", "leaf"]);
    }

    #[test]
    fn orphan_becomes_an_extra_root() {
        let tree = build_trace(&[
            sd("b", Some("missing"), "orphan", 3, 4, SpanStatus::Ok),
            sd("a", None, "root", 0, 9, SpanStatus::Ok),
        ])
        .unwrap();
        let names: Vec<&str> = tree.roots().iter().map(|n| n.span.name.as_str()).collect();
        assert_eq!(names, vec!["root", "orphan"]);
    }

    #[test]
    fn build_trace_rejects_bad_input() {
        let mut other = sd("b", None, "x", 0, 1, SpanStatus::Ok);
        other.trace_id = "f".repeat(32);
        assert_eq!(build_trace(&[]), Err(TraceError::EmptyTrace));
        assert_eq!(
            build_trace(&[sd("a", None, "x", 0, 1, SpanStatus::Ok), other]),
            Err(TraceError::MixedTraces)
        );
        assert_eq!(
            build_trace(&[
                sd("a", None, "x", 0, 1, SpanStatus::Ok),
                sd("a", None, "y", 0, 1, SpanStatus::Ok)
            ]),
            Err(TraceError::DuplicateSpanId("a".into()))
        );
        assert_eq!(
            build_trace(&[
                sd("a", None, "root", 0, 9, SpanStatus::Ok),
                sd("b", Some("c"), "x", 1, 2, SpanStatus::Ok),
                sd("c", Some("b"), "y", 1, 2, SpanStatus::Ok),
            ]),
            Err(TraceError::Cycle)
        );
    }

    #[test]
    fn collector_groups_by_trace_in_first_seen_order() {
        let c = SpanCollector::new();
        let mut b = sd("2", None, "b", 0, 1, SpanStatus::Ok);
        b.trace_id = "f".repeat(32);
        c.export(b.clone());
        c.export(sd("1", None, "a", 0, 1, SpanStatus::Ok));
        c.export(sd("3", Some("1"), "c", 0, 1, SpanStatus::Ok));
        assert_eq!(c.trace_ids(), vec![b.trace_id.clone(), TRACE.to_string()]);
        let names: Vec<String> = c.trace(TRACE).into_iter().map(|s| s.name).collect();
        assert_eq!(names, vec!["a", "c"]);
    }
}
