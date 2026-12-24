//! The second half of `make load-test`: a short real HTTP run.
//!
//! Timings depend on the machine, so only correctness is checked:
//!
//! * no transport errors, and every status is the expected one;
//! * a value belongs to the item that was asked for;
//! * no client ever sees an older version of an item than one it has already
//!   seen or written, which is what a stale entry in either tier would cause;
//! * `/metrics` counts exactly the reads the clients made.
//!
//! Author: Animesh Kumar Dubey

use crate::http::{header, send, Server};
use crate::metrics::read_metric;
use crate::policy::PolicyKind;
use crate::rng::IdMap;
use crate::server::{CacheService, ServiceConfig};
use crate::trace::Workload;
use std::net::SocketAddr;
use std::sync::Arc;
use std::thread;
use std::time::Instant;

/// What the HTTP run saw.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct HttpRun {
    /// Reads of existing items.
    pub reads: u64,
    /// Writes.
    pub writes: u64,
    /// Reads of items that do not exist.
    pub missing: u64,
    /// Answers that were wrong in any way.
    pub errors: u64,
    /// `cae_reads_total` for memory, flash and the database.
    pub by_source: [f64; 3],
    /// Exclusive locks taken by memory hits.
    pub exclusive_locks: f64,
    /// Wall-clock time of the run.
    pub elapsed_ms: u128,
}

impl HttpRun {
    /// No wrong answer, and the metrics agree with the clients.
    pub fn is_correct(&self) -> bool {
        self.errors == 0 && self.by_source.iter().sum::<f64>() == self.reads as f64
    }
}

/// One client: its share of the reads, with a write every 20 requests and a
/// missing item every 50.
fn client(addr: SocketAddr, keys: &[u64], id: usize) -> HttpRun {
    let mut run = HttpRun::default();
    let mut seen: IdMap<u64, u64> = IdMap::default();
    for (i, &key) in keys.iter().enumerate() {
        let path = format!("/items/{key}");
        let ok = if i % 50 == 49 {
            run.missing += 1;
            let reply = send(addr, "GET", "/items/0", &[], "");
            reply.is_ok_and(|(status, _, _)| status == 404)
        } else if i % 20 == 19 {
            run.writes += 1;
            let value = format!("item-{key} by client {id}");
            let reply = send(addr, "PUT", &path, &[], &value);
            let version = reply.ok().and_then(|(_, _, body)| {
                let rest = body.split("\"version\":").nth(1)?;
                rest.split(',').next()?.parse().ok()
            });
            version.is_some_and(|v| seen.insert(key, v).unwrap_or(0) < v)
        } else {
            run.reads += 1;
            let reply = send(addr, "GET", &path, &[], "");
            reply.is_ok_and(|(status, headers, body)| {
                let version = header(&headers, "x-item-version").and_then(|v| v.parse().ok());
                let version: u64 = version.unwrap_or(0);
                status == 200
                    && body.starts_with(&format!("item-{key} "))
                    && seen.insert(key, version).unwrap_or(1) <= version
            })
        };
        run.errors += u64::from(!ok);
    }
    run
}

/// Run `clients` x `per_client` requests against a fresh service on
/// `127.0.0.1:0`.
pub fn http_run(policy: PolicyKind, clients: usize, per_client: usize) -> std::io::Result<HttpRun> {
    let service = Arc::new(CacheService::new(&ServiceConfig {
        policy,
        ..ServiceConfig::default()
    }));
    let server = Server::start("127.0.0.1:0", service.handler())?;
    let addr = server.addr();
    let trace = Workload::Mixed.trace(clients * per_client, 5);
    let keys: Vec<u64> = trace.iter().map(|i| i.key).collect();
    let started = Instant::now();
    let mut total = HttpRun::default();
    thread::scope(|scope| {
        let runs: Vec<_> = keys
            .chunks(per_client)
            .enumerate()
            .map(|(id, keys)| scope.spawn(move || client(addr, keys, id)))
            .collect();
        for run in runs {
            let r = run.join().expect("a client panicked");
            total.reads += r.reads;
            total.writes += r.writes;
            total.missing += r.missing;
            total.errors += r.errors;
        }
    });
    total.elapsed_ms = started.elapsed().as_millis();
    let (_, _, page) = send(addr, "GET", "/metrics", &[], "")?;
    total.by_source = ["memory", "flash", "db"].map(|s| read_metric(&page, "cae_reads_total", s));
    total.exclusive_locks = read_metric(&page, "cae_hit_locks_total", "exclusive");
    Ok(total)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::http::{Handler, Response};

    #[test]
    fn a_small_run_is_correct_for_every_policy() {
        for kind in PolicyKind::ALL {
            let r = http_run(kind, 3, 100).unwrap();
            assert!(r.is_correct(), "{}: {r:?}", kind.as_str());
            assert_eq!((r.reads, r.writes, r.missing), (282, 12, 6));
            let locks = matches!(kind, PolicyKind::Sieve | PolicyKind::S3Fifo);
            assert_eq!(r.exclusive_locks == 0.0, locks, "{}", kind.as_str());
        }
    }

    #[test]
    fn the_checks_notice_old_versions_and_foreign_values() {
        // Always the same version, whatever was written before.
        let stuck: Handler = Arc::new(|_| {
            Response::new(200, "text/plain", "item-7 \"version\":3,".into())
                .with("x-item-version", "2")
        });
        let server = Server::start("127.0.0.1:0", stuck).unwrap();
        // 19 good reads, then a write that says 3, then reads that say 2.
        let r = client(server.addr(), &[7; 30], 0);
        assert_eq!((r.reads, r.writes, r.errors), (29, 1, 1));
        let r = client(server.addr(), &[8; 5], 0);
        assert_eq!(r.errors, 5, "the value of another item");
        assert!(!r.is_correct());
    }
}
