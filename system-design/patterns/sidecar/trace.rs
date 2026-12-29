//! W3C Trace Context (`traceparent`) for the access logs.
//!
//! `traceparent: 00-<trace id, 32 hex>-<parent span id, 16 hex>-<flags, 2 hex>`.
//!
//! Every sidecar a request crosses logs one line with the same trace id and
//! its own span id, so a log query (or a tracing backend) can put the hops
//! back together. The sidecar continues a valid incoming trace, starts a new
//! one when there is none or it is invalid, and sends a child span to the
//! next hop.
//!
//! The one thing a sidecar cannot do alone: link the request that came *in*
//! to the app with the requests the app sends *out*. Only the app knows that
//! its outbound call was made for that inbound request, so the app must copy
//! `traceparent` from one to the other. The demo app does; the lesson's
//! integration test shows the trace breaking when an app does not.
//!
//! Author: Animesh Kumar Dubey

use crate::rng::SplitMix64;
use std::sync::Mutex;

/// The header name.
pub const TRACEPARENT: &str = "traceparent";

/// One position in a trace.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct TraceContext {
    /// 128-bit trace id (never 0).
    pub trace_id: u128,
    /// 64-bit id of the span that sent this request (never 0).
    pub span_id: u64,
    /// The sampled flag.
    pub sampled: bool,
}

impl TraceContext {
    /// Parse a version-00 `traceparent`; `None` if it is not valid (wrong
    /// length or version, upper-case or non-hex digits, all-zero ids).
    pub fn parse(h: &str) -> Option<TraceContext> {
        let h = h.trim();
        let parts: Vec<&str> = h.split('-').collect();
        if parts.len() != 4 || h.len() != 55 || parts[0] != "00" {
            return None;
        }
        let lower_hex = |s: &str| {
            s.bytes()
                .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
        };
        if !parts.iter().all(|p| lower_hex(p))
            || parts[1].len() != 32
            || parts[2].len() != 16
            || parts[3].len() != 2
        {
            return None;
        }
        let trace_id = u128::from_str_radix(parts[1], 16).ok()?;
        let span_id = u64::from_str_radix(parts[2], 16).ok()?;
        let flags = u8::from_str_radix(parts[3], 16).ok()?;
        if trace_id == 0 || span_id == 0 {
            return None;
        }
        Some(TraceContext {
            trace_id,
            span_id,
            sampled: flags & 1 == 1,
        })
    }

    /// The header value.
    pub fn header(&self) -> String {
        format!(
            "00-{:032x}-{:016x}-{:02x}",
            self.trace_id, self.span_id, self.sampled as u8
        )
    }

    /// The trace id as 32 hex digits (the field in every log line).
    pub fn trace_hex(&self) -> String {
        format!("{:032x}", self.trace_id)
    }

    /// The same trace with a new span id: what this hop sends onwards.
    pub fn child(&self, span_id: u64) -> TraceContext {
        TraceContext { span_id, ..*self }
    }
}

/// Span and trace ids from a seeded generator. A worked example seeds it
/// with a constant and gets the same ids every run; a real sidecar must get
/// a new seed at every start (see [`crate::proxy::fresh_seed`]), or a
/// restarted pod would hand out the ids of its last life again.
#[derive(Debug)]
pub struct IdGen(Mutex<SplitMix64>);

impl IdGen {
    /// A generator with this seed.
    pub fn new(seed: u64) -> Self {
        IdGen(Mutex::new(SplitMix64::new(seed)))
    }

    /// A new non-zero span id.
    pub fn span(&self) -> u64 {
        let mut r = self.0.lock().unwrap_or_else(|p| p.into_inner());
        loop {
            let v = r.next_u64();
            if v != 0 {
                return v;
            }
        }
    }

    /// A new trace (sampled) with a new span id.
    pub fn new_trace(&self) -> TraceContext {
        let hi = self.span() as u128;
        let lo = self.span() as u128;
        TraceContext {
            trace_id: (hi << 64) | lo,
            span_id: self.span(),
            sampled: true,
        }
    }

    /// Continue `incoming` if it is a valid header, else start a trace.
    /// Returns the context for this hop and whether a trace was continued.
    pub fn continue_or_start(&self, incoming: Option<&str>) -> (TraceContext, bool) {
        match incoming.and_then(TraceContext::parse) {
            Some(t) => (t.child(self.span()), true),
            None => (self.new_trace(), false),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_the_spec_example_and_round_trips() {
        let h = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        let t = TraceContext::parse(h).unwrap();
        assert_eq!(t.trace_id, 0x4bf92f3577b34da6a3ce929d0e0e4736);
        assert_eq!(t.span_id, 0x00f067aa0ba902b7);
        assert!(t.sampled);
        assert_eq!(t.header(), h);
        assert_eq!(t.trace_hex(), "4bf92f3577b34da6a3ce929d0e0e4736");
        let c = t.child(7);
        assert_eq!((c.trace_id, c.span_id), (t.trace_id, 7));
    }

    #[test]
    fn rejects_invalid_headers() {
        for bad in [
            "",
            "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7",
            "01-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
            "00-4BF92F3577B34DA6A3CE929D0E0E4736-00f067aa0ba902b7-01",
            "00-00000000000000000000000000000000-00f067aa0ba902b7-01",
            "00-4bf92f3577b34da6a3ce929d0e0e4736-0000000000000000-01",
            "00-4bf92f3577b34da6a3ce929d0e0e473g-00f067aa0ba902b7-01",
            "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01-extra",
        ] {
            assert!(TraceContext::parse(bad).is_none(), "{bad}");
        }
    }

    #[test]
    fn ids_are_seeded_and_continue_or_start() {
        let (a, b) = (IdGen::new(5), IdGen::new(5));
        assert_eq!(a.new_trace(), b.new_trace());
        let g = IdGen::new(1);
        let (t, continued) = g.continue_or_start(None);
        assert!(!continued && t.trace_id != 0 && t.span_id != 0);
        let (c, continued) = g.continue_or_start(Some(&t.header()));
        assert!(continued);
        assert_eq!(c.trace_id, t.trace_id);
        assert_ne!(c.span_id, t.span_id);
        let (n, continued) = g.continue_or_start(Some("garbage"));
        assert!(!continued);
        assert_ne!(n.trace_id, t.trace_id);
    }
}
