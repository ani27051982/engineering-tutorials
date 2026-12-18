//! The second half of `make load-test`: a short real HTTP run against the
//! service on `127.0.0.1:0`, with a node added while clients are writing.
//!
//! `clients` threads act as smart clients. Each fetches `GET /routing`,
//! computes the partition of a key itself, and talks straight to the node
//! its cache names (`/node/{n}/kv/{key}` with `X-Epoch`). On `421 MOVED` it
//! updates that cache entry from `X-Leader` and `X-Epoch` and retries; on
//! `503` it waits (`X-Retry-After-Ms` for `TRY_AGAIN`, or refreshes the
//! whole table for `UNAVAILABLE`). Each client writes its own keys and reads
//! each one straight back, so a read that does not return the last
//! acknowledged value is a stale read.
//!
//! Once a third of the operations are done, node `n5` is added and the
//! placement driver moves partitions onto it, throttled. After the clients
//! finish and the rebalancer is idle, every key is read again through the
//! gateway. Timings depend on the machine, so only correctness is checked:
//! no errors, no stale reads, no lost writes, moves actually happened, and
//! `/metrics` counts exactly what the clients saw.
//!
//! Author: Animesh Kumar Dubey

use crate::cluster::{partition_of, ClusterConfig, NodeId};
use crate::http::{send, Server};
use crate::metrics::Histogram;
use crate::planner::RebalanceConfig;
use crate::server::{Service, ServiceConfig};
use std::collections::BTreeMap;
use std::net::SocketAddr;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::thread;
use std::time::{Duration, Instant};

/// Settings for [`http_run`].
#[derive(Debug, Clone)]
pub struct HttpRunConfig {
    /// Client threads.
    pub clients: usize,
    /// Operations per client (alternating write and read-back).
    pub ops_per_client: usize,
    /// Distinct keys per client.
    pub keys_per_client: usize,
    /// Keys preloaded before the run (100-byte values).
    pub preload_keys: u64,
    /// Copy bandwidth cap per node, bytes per second.
    pub throttle_bytes_per_s: u64,
}

impl Default for HttpRunConfig {
    fn default() -> Self {
        HttpRunConfig {
            clients: 8,
            ops_per_client: 600,
            keys_per_client: 50,
            preload_keys: 5_000,
            throttle_bytes_per_s: 512 * 1024,
        }
    }
}

/// What the HTTP run measured.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HttpRun {
    /// Key operations the clients completed or gave up on.
    pub ops: u64,
    /// HTTP requests to node endpoints (an operation that was redirected
    /// costs more than one).
    pub requests: u64,
    /// Writes acknowledged (`200`).
    pub puts_ok: u64,
    /// Reads answered (`200`).
    pub gets_ok: u64,
    /// `421 MOVED` answers the clients followed.
    pub moved: u64,
    /// `503 TRY_AGAIN` answers (a partition frozen for its flip).
    pub try_again: u64,
    /// `503 UNAVAILABLE` answers.
    pub unavailable: u64,
    /// Operations that failed (transport error, unexpected status, or no
    /// success within 10 attempts).
    pub errors: u64,
    /// Reads during the run that did not return the client's last
    /// acknowledged value.
    pub stale_reads: u64,
    /// Keys whose last acknowledged value was missing or different when
    /// read through the gateway after the run.
    pub lost_writes: u64,
    /// Keys checked after the run.
    pub keys_checked: u64,
    /// Partition replica moves flipped (from `/metrics`).
    pub moves: u64,
    /// Bytes copied by those moves.
    pub bytes_moved: u64,
    /// Longest write freeze of a flip, milliseconds.
    pub freeze_ms_max: u64,
    /// Partition replicas on the new node after the run.
    pub new_node_partitions: u64,
    /// Time from adding the node to the rebalancer going idle.
    pub rebalance_ms: u64,
    /// Wall-clock time of the client phase.
    pub elapsed_ms: u64,
    /// Operations per second.
    pub ops_per_s: u64,
    /// Client-side latency of every operation, microseconds (p50, p95, p99).
    pub all_us: (u64, u64, u64),
    /// The same for operations that started while moves were running.
    pub during_us: (u64, u64, u64),
    /// Operations that started while moves were running.
    pub during_ops: u64,
    /// `pr_kv_ops_total{op="put",result="ok"}` minus `puts_ok`
    /// (must be 0).
    pub metrics_put_mismatch: i64,
    /// `pr_kv_ops_total{op="get",result="ok"}` minus the reads that
    /// answered 200 (must be 0).
    pub metrics_get_mismatch: i64,
    /// `pr_kv_ops_total{result="moved"}` minus `moved` and the redirects
    /// the gateway followed during the final check (must be 0).
    pub metrics_moved_mismatch: i64,
}

impl HttpRun {
    /// No errors, nothing stale or lost, the moves happened, and the
    /// metrics agree with what the clients saw.
    pub fn is_correct(&self) -> bool {
        self.errors == 0
            && self.stale_reads == 0
            && self.lost_writes == 0
            && self.moves > 0
            && self.new_node_partitions > 0
            && self.puts_ok + self.gets_ok == self.ops
            && self.metrics_put_mismatch == 0
            && self.metrics_get_mismatch == 0
            && self.metrics_moved_mismatch == 0
    }
}

/// Sum the samples of one metric whose label set contains `filter`.
pub fn metric_sum(text: &str, name: &str, filter: &str) -> u64 {
    text.lines()
        .filter(|l| l.starts_with(name) && l[name.len()..].starts_with('{') && l.contains(filter))
        .filter_map(|l| l.rsplit(' ').next()?.parse::<f64>().ok())
        .sum::<f64>() as u64
}

/// The value of an unlabelled metric.
pub fn metric_value(text: &str, name: &str) -> u64 {
    text.lines()
        .find(|l| l.starts_with(name) && l[name.len()..].starts_with(' '))
        .and_then(|l| l.rsplit(' ').next()?.parse::<f64>().ok())
        .unwrap_or(0.0) as u64
}

/// Parse `GET /routing` into `(epoch, leader)` per partition. The service
/// writes this JSON itself, so a tiny scanner is enough (no JSON crate in
/// the library).
pub fn parse_routing(body: &str) -> Vec<(u64, Option<NodeId>)> {
    let mut out = Vec::new();
    for chunk in body.split("{\"partition\":").skip(1) {
        let epoch = chunk
            .split("\"epoch\":")
            .nth(1)
            .and_then(|s| s.split(|c: char| !c.is_ascii_digit()).next())
            .and_then(|s| s.parse().ok())
            .unwrap_or(0);
        let leader = chunk
            .split("\"replicas\":[")
            .nth(1)
            .and_then(|s| s.strip_prefix("\"n"))
            .and_then(|s| s.split('"').next())
            .and_then(|s| s.parse().ok());
        out.push((epoch, leader));
    }
    out
}

fn header<'a>(h: &'a [(String, String)], name: &str) -> Option<&'a str> {
    h.iter().find(|(k, _)| k == name).map(|(_, v)| v.as_str())
}

#[derive(Default)]
struct ClientTally {
    requests: u64,
    puts_ok: u64,
    gets_ok: u64,
    moved: u64,
    try_again: u64,
    unavailable: u64,
    errors: u64,
    stale: u64,
    /// (start offset in microseconds since the run began, latency).
    samples: Vec<(u64, u64)>,
    last: BTreeMap<String, String>,
}

fn refresh(addr: SocketAddr, cache: &mut Vec<(u64, Option<NodeId>)>) {
    if let Ok((200, _, body)) = send(addr, "GET", "/routing", &[], "") {
        let fresh = parse_routing(&body);
        if !fresh.is_empty() {
            *cache = fresh;
        }
    }
}

/// One operation against the node the cache names, following redirects.
/// Returns the body of the `200`, or `None` if it failed.
fn smart_op(
    addr: SocketAddr,
    cache: &mut Vec<(u64, Option<NodeId>)>,
    t: &mut ClientTally,
    method: &str,
    key: &str,
    value: &str,
) -> Option<String> {
    let p = partition_of(key, cache.len() as u32) as usize;
    for _ in 0..10 {
        let (epoch, leader) = cache[p];
        let Some(n) = leader else {
            refresh(addr, cache);
            thread::sleep(Duration::from_millis(20));
            continue;
        };
        let e = epoch.to_string();
        t.requests += 1;
        let r = send(
            addr,
            method,
            &format!("/node/n{n}/kv/{key}"),
            &[("X-Epoch", &e)],
            value,
        );
        match r {
            Ok((200, _, body)) => return Some(body),
            Ok((421, h, _)) => {
                t.moved += 1;
                let leader =
                    header(&h, "x-leader").and_then(|l| l.trim_start_matches('n').parse().ok());
                let epoch = header(&h, "x-epoch")
                    .and_then(|v| v.parse().ok())
                    .unwrap_or(epoch);
                if leader.is_some() {
                    cache[p] = (epoch, leader);
                } else {
                    refresh(addr, cache);
                }
            }
            Ok((503, h, body)) if body.contains("\"try_again\"") => {
                t.try_again += 1;
                let ms = header(&h, "x-retry-after-ms")
                    .and_then(|v| v.parse().ok())
                    .unwrap_or(2);
                thread::sleep(Duration::from_millis(ms));
            }
            Ok((503, _, _)) => {
                t.unavailable += 1;
                refresh(addr, cache);
                thread::sleep(Duration::from_millis(20));
            }
            _ => return None,
        }
    }
    None
}

fn json_field<'a>(body: &'a str, name: &str) -> Option<&'a str> {
    let rest = body.split(&format!("\"{name}\":\"")).nth(1)?;
    rest.split('"').next()
}

/// Run the clients against a fresh service, add node `n5` a third of the
/// way through, and check the results.
pub fn http_run(cfg: &HttpRunConfig) -> std::io::Result<HttpRun> {
    let svc = Arc::new(
        Service::new(ServiceConfig {
            nodes: 4,
            cluster: ClusterConfig::default(),
            rebalance: RebalanceConfig {
                chunk_bytes: 16 * 1024,
                bytes_per_s: Some(cfg.throttle_bytes_per_s),
                ..RebalanceConfig::default()
            },
            preload_keys: cfg.preload_keys,
            preload_value_bytes: 100,
            flip_delay_ms: 2,
            tick_ms: 100,
        })
        .map_err(std::io::Error::other)?,
    );
    let bg = svc.spawn_background();
    let server = Server::start("127.0.0.1:0", svc.clone().handler())?;
    let addr = server.local_addr();
    let done = Arc::new(AtomicU64::new(0));
    let started = Instant::now();
    let handles: Vec<_> = (0..cfg.clients)
        .map(|c| {
            let done = done.clone();
            let cfg = cfg.clone();
            thread::spawn(move || {
                let mut t = ClientTally::default();
                let mut cache = Vec::new();
                refresh(addr, &mut cache);
                if cache.is_empty() {
                    t.errors += cfg.ops_per_client as u64;
                    return t;
                }
                for i in 0..cfg.ops_per_client {
                    let key = format!("c{c}:k{:03}", (i / 2) % cfg.keys_per_client);
                    let t0 = Instant::now();
                    let start = started.elapsed().as_micros() as u64;
                    if i % 2 == 0 {
                        let value = format!("c{c}-op{i}");
                        match smart_op(addr, &mut cache, &mut t, "PUT", &key, &value) {
                            Some(_) => {
                                t.puts_ok += 1;
                                t.last.insert(key, value);
                            }
                            None => t.errors += 1,
                        }
                    } else {
                        match smart_op(addr, &mut cache, &mut t, "GET", &key, "") {
                            Some(body) => {
                                t.gets_ok += 1;
                                if json_field(&body, "value")
                                    != t.last.get(&key).map(String::as_str)
                                {
                                    t.stale += 1;
                                }
                            }
                            None => t.errors += 1,
                        }
                    }
                    t.samples.push((start, t0.elapsed().as_micros() as u64));
                    done.fetch_add(1, Ordering::Relaxed);
                }
                t
            })
        })
        .collect();

    // Add the node a third of the way through, then time the rebalance.
    let total_ops = (cfg.clients * cfg.ops_per_client) as u64;
    while done.load(Ordering::Relaxed) < total_ops / 3
        && started.elapsed() < Duration::from_secs(30)
    {
        thread::sleep(Duration::from_millis(1));
    }
    let add_us = started.elapsed().as_micros() as u64;
    let (status, _, body) = send(addr, "POST", "/admin/nodes?id=5", &[], "")?;
    if status != 202 {
        return Err(std::io::Error::other(format!(
            "adding n5 answered {status}: {body}"
        )));
    }
    let mut idle_us = None;
    let mut tallies = Vec::new();
    let mut handles = handles.into_iter().peekable();
    while handles.peek().is_some() || idle_us.is_none() {
        if idle_us.is_none() {
            if let Ok((200, _, b)) = send(addr, "GET", "/rebalance", &[], "") {
                if b.starts_with("{\"idle\":true") {
                    idle_us = Some(started.elapsed().as_micros() as u64);
                }
            }
            if started.elapsed() > Duration::from_secs(60) {
                idle_us = Some(started.elapsed().as_micros() as u64);
            }
        }
        while let Some(h) = handles.next_if(|h| h.is_finished()) {
            tallies.push(
                h.join()
                    .map_err(|_| std::io::Error::other("client panicked"))?,
            );
        }
        thread::sleep(Duration::from_millis(5));
    }
    let idle_us = idle_us.unwrap_or(add_us);
    let elapsed = started.elapsed();
    svc.wait_idle(Duration::from_secs(10));

    // Every key's last acknowledged value must still be there.
    let mut lost = 0;
    let mut checked = 0;
    let mut verify_gets = 0;
    for t in &tallies {
        for (key, value) in &t.last {
            checked += 1;
            match send(addr, "GET", &format!("/kv/{key}"), &[], "") {
                Ok((200, _, body)) => {
                    verify_gets += 1;
                    if json_field(&body, "value") != Some(value.as_str()) {
                        lost += 1;
                    }
                }
                _ => lost += 1,
            }
        }
    }
    let (_, _, text) = send(addr, "GET", "/metrics", &[], "")?;
    server.shutdown();
    svc.stop();
    let _ = bg.join();

    let all = Histogram::fine_us();
    let during = Histogram::fine_us();
    let mut sum = ClientTally::default();
    for t in &tallies {
        sum.requests += t.requests;
        sum.puts_ok += t.puts_ok;
        sum.gets_ok += t.gets_ok;
        sum.moved += t.moved;
        sum.try_again += t.try_again;
        sum.unavailable += t.unavailable;
        sum.errors += t.errors;
        sum.stale += t.stale;
        for &(start, us) in &t.samples {
            all.observe(us);
            if start >= add_us && start < idle_us {
                during.observe(us);
            }
        }
    }
    let ops = sum.puts_ok + sum.gets_ok + sum.errors;
    Ok(HttpRun {
        ops,
        requests: sum.requests,
        puts_ok: sum.puts_ok,
        gets_ok: sum.gets_ok,
        moved: sum.moved,
        try_again: sum.try_again,
        unavailable: sum.unavailable,
        errors: sum.errors,
        stale_reads: sum.stale,
        lost_writes: lost,
        keys_checked: checked,
        moves: metric_value(&text, "pr_moves_total"),
        bytes_moved: metric_value(&text, "pr_bytes_moved_total"),
        freeze_ms_max: metric_value(&text, "pr_freeze_ms_max"),
        new_node_partitions: metric_sum(&text, "pr_node_partitions", "node=\"n5\""),
        rebalance_ms: idle_us.saturating_sub(add_us) / 1000,
        elapsed_ms: elapsed.as_millis() as u64,
        ops_per_s: (ops as f64 / elapsed.as_secs_f64().max(1e-9)) as u64,
        all_us: all.percentiles(),
        during_us: during.percentiles(),
        during_ops: during.count(),
        metrics_put_mismatch: metric_sum(&text, "pr_kv_ops_total", "op=\"put\",result=\"ok\"")
            as i64
            - sum.puts_ok as i64,
        metrics_get_mismatch: metric_sum(&text, "pr_kv_ops_total", "op=\"get\",result=\"ok\"")
            as i64
            - (sum.gets_ok + verify_gets) as i64,
        metrics_moved_mismatch: metric_sum(&text, "pr_kv_ops_total", "result=\"moved\"") as i64
            - (sum.moved + metric_value(&text, "pr_gateway_redirects_total")) as i64,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_the_routing_table() {
        let body = "{\"version\":3,\"partitions\":2,\"routes\":[{\"partition\":0,\"epoch\":4,\"replicas\":[\"n2\",\"n3\"]},{\"partition\":1,\"epoch\":1,\"replicas\":[]}]}";
        assert_eq!(parse_routing(body), vec![(4, Some(2)), (1, None)]);
    }

    #[test]
    fn sums_metrics() {
        let text = "pr_kv_ops_total{op=\"put\",result=\"ok\"} 7\npr_kv_ops_total{op=\"get\",result=\"ok\"} 3\npr_moves_total 5\n";
        assert_eq!(metric_sum(text, "pr_kv_ops_total", "result=\"ok\""), 10);
        assert_eq!(metric_value(text, "pr_moves_total"), 5);
        assert_eq!(metric_value(text, "pr_moves"), 0);
    }

    #[test]
    fn a_small_run_is_correct() {
        let run = http_run(&HttpRunConfig {
            clients: 2,
            ops_per_client: 120,
            keys_per_client: 10,
            preload_keys: 500,
            throttle_bytes_per_s: 4 << 20,
        })
        .unwrap();
        assert!(run.is_correct(), "{run:?}");
    }
}
