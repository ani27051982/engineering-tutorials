//! Session guarantees on top of an eventually consistent store, with a
//! client-side version token.
//!
//! The store itself only promises that replicas converge. A client can get
//! much more for itself by remembering what it has seen:
//!
//! * **Read your writes**: after a write is acknowledged, the token holds
//!   its version for that key.
//! * **Monotonic reads**: after a read, the token holds the version read.
//! * **Causal consistency** (with `causal = true`): every write carries the
//!   writer's token as its dependencies, and a reader merges the
//!   dependencies of each version it reads into its own token. Reading a
//!   post written by someone who had seen a photo then requires at least
//!   that photo version.
//!
//! Each read asks for at least the token's version of the key
//! ([`crate::cluster::Request::at_least`]): the coordinator, even at level
//! ONE, waits until some replica has a version that new, so a lagging
//! replica is skipped rather than served. These are Terry et al.'s session
//! guarantees (1994), the same idea as MongoDB's causally consistent
//! sessions (operation time plus cluster time) and the version tokens that
//! several stores hand to clients. The token is small: one timestamp per key
//! touched (real systems compress it to one timestamp per partition or a
//! single hybrid logical clock).
//!
//! The price is availability for a client that loses every replica holding
//! its newest version: it gets `Unavailable` rather than old data ("sticky
//! availability": available as long as the client keeps talking to replicas
//! that have its data).
//!
//! Author: Animesh Kumar Dubey

use crate::cluster::{Cl, OpResult, Request};
use crate::version::Ts;
use std::collections::BTreeMap;
use std::sync::Arc;

/// A client's session: its id, region and token.
#[derive(Debug, Clone)]
pub struct Session {
    /// Client id.
    pub client: u64,
    /// Region (coordinators are picked there).
    pub region: usize,
    /// Key -> the oldest version this session may read.
    pub token: BTreeMap<String, Ts>,
    /// Also track and require causal dependencies.
    pub causal: bool,
}

impl Session {
    /// A session with an empty token.
    pub fn new(client: u64, region: usize, causal: bool) -> Self {
        Session {
            client,
            region,
            token: BTreeMap::new(),
            causal,
        }
    }

    /// The version this session needs for `key` ([`Ts::ZERO`] if none).
    pub fn floor(&self, key: &str) -> Ts {
        self.token.get(key).copied().unwrap_or(Ts::ZERO)
    }

    fn raise(&mut self, key: &str, ts: Ts) {
        let e = self.token.entry(key.to_string()).or_insert(Ts::ZERO);
        *e = (*e).max(ts);
    }

    /// A read that must return at least the token's version.
    pub fn get(&self, key: &str, cl: Cl) -> Request {
        Request::get(self.client, self.region, key, cl).at_least(self.floor(key))
    }

    /// A write that carries the token as its causal dependencies.
    pub fn put(&self, key: &str, value: &str, cl: Cl) -> Request {
        let r = Request::put(self.client, self.region, key, value, cl);
        if self.causal {
            r.with_deps(Arc::new(self.token.clone()))
        } else {
            r
        }
    }

    /// Record what a request returned (successful requests only).
    pub fn observe(&mut self, r: &OpResult) {
        if !r.ok() {
            return;
        }
        self.raise(&r.key, r.ts());
        if self.causal && r.op == "get" {
            for v in &r.versions {
                for (k, ts) in v.deps.iter() {
                    self.raise(k, *ts);
                }
            }
        }
    }

    /// The token as text: `key=micros.node` pairs joined by `,` (keys are
    /// restricted to letters, digits, `_`, `-` and `.` by the service).
    pub fn encode(&self) -> String {
        let parts: Vec<String> = self
            .token
            .iter()
            .map(|(k, t)| format!("{k}={}", t.encode()))
            .collect();
        parts.join(",")
    }

    /// [`Session::encode`] in at most `max` bytes. When the token is too long
    /// its oldest versions are left out, but never `last`, the key just
    /// used: for a forgotten key the session promises nothing any more.
    pub fn encode_within(&self, max: usize, last: &str) -> String {
        let mut entries: Vec<(&String, &Ts)> = self.token.iter().collect();
        entries.sort_by_key(|(k, t)| (k.as_str() != last, std::cmp::Reverse(**t)));
        let mut left = max + 1; // the first entry needs no comma
        let mut short = Session {
            token: BTreeMap::new(),
            ..self.clone()
        };
        for (k, t) in entries {
            let len = k.len() + t.encode().len() + 2;
            if len > left {
                break;
            }
            left -= len;
            short.token.insert(k.clone(), *t);
        }
        short.encode()
    }

    /// Parse [`Session::encode`]'s form into a token.
    pub fn decode(s: &str) -> Option<BTreeMap<String, Ts>> {
        let mut out = BTreeMap::new();
        for part in s.split(',').filter(|p| !p.is_empty()) {
            let (k, t) = part.split_once('=')?;
            out.insert(k.to_string(), Ts::parse(t)?);
        }
        Some(out)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::cluster::{Cluster, ClusterConfig};

    #[test]
    fn token_round_trips_and_rejects_garbage() {
        let mut s = Session::new(1, 0, false);
        s.raise("a", Ts { micros: 5, node: 1 });
        s.raise("b.c", Ts { micros: 9, node: 0 });
        s.raise("a", Ts { micros: 3, node: 0 });
        assert_eq!(s.encode(), "a=5.1,b.c=9.0");
        assert_eq!(Session::decode(&s.encode()), Some(s.token.clone()));
        assert_eq!(Session::decode("a"), None);
        assert_eq!(Session::decode(""), Some(BTreeMap::new()));
    }

    #[test]
    fn a_token_over_its_limit_forgets_its_oldest_versions() {
        let mut s = Session::new(1, 0, false);
        for i in 0..50u64 {
            let ts = Ts {
                micros: 100 + i,
                node: 0,
            };
            s.raise(&format!("k{i:02}"), ts);
        }
        assert_eq!(s.encode_within(10_000, "k00"), s.encode());
        // k00 was just read again: it stays although its version is the oldest.
        let short = s.encode_within(29, "k00");
        assert_eq!(short, "k00=100.0,k48=148.0,k49=149.0");
        assert_eq!(s.encode_within(28, "k00"), "k00=100.0,k49=149.0");
    }

    #[test]
    fn a_session_reads_its_write_through_a_lagging_replica() {
        let mut c = Cluster::new(ClusterConfig {
            anti_entropy_ms: None,
            ..ClusterConfig::two_regions()
        });
        // b0 -> b1 is slow: b1 learns about writes coordinated by b0 late.
        c.net.set_link_delay(3, 4, 300_000);
        let mut plain = Session::new(1, 1, false);
        plain.token.clear();
        let w = c.exec(Request::put(1, 1, "k", "v1", Cl::One).via(3));
        // Without a token, a ONE read on b1 returns nothing yet.
        let r = c.exec(Request::get(1, 1, "k", Cl::One).via(4));
        assert_eq!(r.value(), None);
        // With one, b1 waits for a replica that has the write.
        plain.observe(&w);
        let r = c.exec(plain.get("k", Cl::One).via(4));
        assert_eq!(r.value().as_deref(), Some("v1"));
        assert!(
            r.latency_us() > 60_000,
            "it had to hear from us-east: {}",
            r.latency_us()
        );
    }
}
