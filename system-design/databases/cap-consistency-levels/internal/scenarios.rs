//! The worked examples of the README, as deterministic scripts.
//!
//! Each returns a JSON value. `make golden` writes them to
//! `tests/regression/golden/<name>.json`, the regression tests compare them
//! with those files, `make run-all` prints them, and the diagram module
//! draws its numbers from them. Everything runs on the virtual clock with
//! fixed seeds, so the output is the same on every machine.
//!
//! This file is included with `#[path]` by the golden generator, the
//! scenarios example and the regression tests (it uses serde_json, a
//! dev-dependency, so it cannot live in the library).
//!
//! Author: Animesh Kumar Dubey

#![allow(dead_code)]

use cap_consistency_levels::checker::{check_linearizable, check_sessions, HKind, HOp};
use cap_consistency_levels::cluster::{
    Cl, Cluster, ClusterConfig, CrdtOp, OpResult, Outcome, ReadRepair, Request,
};
use cap_consistency_levels::merkle::{leaf_of, MerkleTree};
use cap_consistency_levels::quorum::{guaranteed_overlap, overlap};
use cap_consistency_levels::ring::{load_by_node, Ring};
use cap_consistency_levels::rng::{hash_str, round_to, Zipf};
use cap_consistency_levels::session::Session;
use cap_consistency_levels::sim::{retry_storm, run_standard, SimReport};
use cap_consistency_levels::version::{Resolution, Val};
use serde_json::{json, Value};
use std::collections::BTreeSet;

/// Every scenario, in README order: (golden file name, value).
pub fn all() -> Vec<(&'static str, Value)> {
    vec![
        ("quorum_math", quorum_math()),
        ("linearizability", linearizability()),
        ("sessions", sessions()),
        ("cap", cap()),
        ("sloppy_quorum", sloppy_quorum()),
        ("anti_entropy", anti_entropy()),
        ("loadtest", loadtest()),
    ]
}

fn ms(us: u64) -> f64 {
    round_to(us as f64 / 1000.0, 2)
}

fn quiet() -> ClusterConfig {
    ClusterConfig {
        anti_entropy_ms: None,
        ..ClusterConfig::two_regions()
    }
}

fn op_json(c: &Cluster, who: &str, r: &OpResult) -> Value {
    json!({
        "who": who,
        "op": r.op,
        "cl": r.cl.as_str(),
        "via": c.node_name(r.coordinator),
        "start_ms": ms(r.start_us),
        "end_ms": ms(r.end_us),
        "outcome": r.outcome.as_str(),
        "value": r.value(),
    })
}

// ---------------------------------------------------------------------------
// 1. Quorum arithmetic
// ---------------------------------------------------------------------------

/// R + W > N by enumeration, what each level waits for with rf = [3, 2],
/// which (write level, read level) pairs always overlap, and four runs on
/// the cluster that show the difference.
pub fn quorum_math() -> Value {
    let n = 5;
    let mut table = Vec::new();
    for r in 1..=n {
        for w in 1..=n {
            let (total, hit) = overlap(n, r, w);
            table.push(json!({
                "r": r, "w": w, "pairs": total, "overlapping": hit,
                "overlap_pct": round_to(100.0 * hit as f64 / total as f64, 1),
                "r_plus_w_gt_n": r + w > n,
            }));
        }
    }
    let region_of = [0, 0, 0, 1, 1];
    let rf = [3, 2];
    let names = ["a0", "a1", "a2", "b0", "b1"];
    let block_for: Vec<Value> = Cl::EVERY
        .iter()
        .map(|cl| {
            let f = |reg| {
                let (t, l) = cl.block_for(&rf, reg);
                t.max(l)
            };
            json!({"cl": cl.as_str(), "us_east": f(0), "eu_west": f(1)})
        })
        .collect();
    let region = ["us-east", "eu-west"];
    let pairs: Vec<Value> = [
        (Cl::Quorum, 0, Cl::Quorum, 1),
        (Cl::All, 0, Cl::One, 1),
        (Cl::One, 1, Cl::All, 0),
        (Cl::LocalQuorum, 0, Cl::LocalQuorum, 0),
        (Cl::LocalQuorum, 1, Cl::LocalQuorum, 1),
        (Cl::LocalQuorum, 0, Cl::LocalQuorum, 1),
        (Cl::Quorum, 0, Cl::LocalQuorum, 1),
        (Cl::One, 0, Cl::Quorum, 0),
    ]
    .iter()
    .map(|&(wc, wr, rc, rr)| {
        let g = guaranteed_overlap(wc, wr, rc, rr, &region_of, &rf);
        let mut v = json!({
            "write": format!("{} in {}", wc.as_str(), region[wr]),
            "read": format!("{} in {}", rc.as_str(), region[rr]),
            "guaranteed": g.is_ok(),
        });
        if let Err((w, r)) = g {
            v["written_on"] = json!(w.iter().map(|&i| names[i]).collect::<Vec<_>>());
            v["read_from"] = json!(r.iter().map(|&i| names[i]).collect::<Vec<_>>());
        }
        v
    })
    .collect();

    // Runs on the cluster.
    let mut demos = Vec::new();
    for (case, wcl, rcl, gap_ms) in [
        (
            "LOCAL_QUORUM write in us-east, LOCAL_QUORUM read in eu-west 10 ms later",
            Cl::LocalQuorum,
            Cl::LocalQuorum,
            10,
        ),
        (
            "LOCAL_QUORUM write in us-east, LOCAL_QUORUM read in eu-west 100 ms later",
            Cl::LocalQuorum,
            Cl::LocalQuorum,
            100,
        ),
        (
            "QUORUM write in us-east, QUORUM read in eu-west 10 ms later",
            Cl::Quorum,
            Cl::Quorum,
            10,
        ),
    ] {
        let mut c = Cluster::new(quiet());
        c.exec(Request::put(1, 0, "k", "v1", Cl::All).via(0));
        let w = c.exec(Request::put(1, 0, "k", "v2", wcl).via(0));
        c.advance(gap_ms);
        let r = c.exec(Request::get(2, 1, "k", rcl).via(3));
        demos.push(json!({
            "case": case,
            "write_ms": ms(w.latency_us()),
            "read_ms": ms(r.latency_us()),
            "read_value": r.value(),
            "stale": r.value().as_deref() != Some("v2"),
        }));
    }
    {
        let mut c = Cluster::new(quiet());
        c.exec(Request::put(1, 0, "k", "v1", Cl::All).via(0));
        c.partition_regions();
        c.advance(1_500);
        let w = c.exec(Request::put(2, 1, "k", "v2", Cl::One).via(3));
        let r = c.exec(Request::get(1, 0, "k", Cl::One).via(0));
        let q = c.exec(Request::get(1, 0, "k", Cl::Quorum).via(0));
        demos.push(json!({
            "case": "ONE write in eu-west during a partition, ONE read in us-east",
            "write_ms": ms(w.latency_us()),
            "read_ms": ms(r.latency_us()),
            "read_value": r.value(),
            "stale": r.value().as_deref() != Some("v2"),
            "quorum_read_value": q.value(),
        }));
    }
    json!({
        "n": n,
        "r_w_table": table,
        "rf": {"us_east": 3, "eu_west": 2},
        "block_for": block_for,
        "pairs": pairs,
        "runs": demos,
    })
}

// ---------------------------------------------------------------------------
// 2. Linearizability
// ---------------------------------------------------------------------------

fn hist_json(name: &str, h: &[HOp], note: &str) -> Value {
    let r = check_linearizable(h, 100_000);
    let ops: Vec<Value> = h
        .iter()
        .map(|o| {
            json!({
                "client": o.client,
                "op": if o.kind == HKind::Write { "write" } else { "read" },
                "value": o.write_id,
                "invoke": o.invoke,
                "complete": o.complete,
                "outcome": o.outcome.as_str(),
            })
        })
        .collect();
    json!({
        "name": name,
        "note": note,
        "ops": ops,
        "linearizable": r.linearizable(),
        "segments": r.segments,
        "states_explored": r.states,
    })
}

/// The checker on four small histories, then the cluster producing a
/// new-then-old read pair (QUORUM without read repair) and the same script
/// with blocking read repair.
pub fn linearizability() -> Value {
    use HKind::{Read, Write};
    use Outcome::{Ok, Timeout};
    let h = |c, k, i, r, o, v| HOp::new(c, "x", k, i, r, o, v);
    let histories = vec![
        hist_json(
            "overlapping write and read",
            &[h(1, Write, 0, 10, Ok, 1), h(2, Read, 5, 15, Ok, 0)],
            "the read may be ordered before the write: linearizable",
        ),
        hist_json(
            "stale read",
            &[h(1, Write, 0, 10, Ok, 1), h(2, Read, 20, 30, Ok, 0)],
            "the write finished before the read started, yet the read missed it",
        ),
        hist_json(
            "new then old",
            &[
                h(1, Write, 0, 100, Ok, 1),
                h(2, Read, 10, 20, Ok, 1),
                h(3, Read, 30, 40, Ok, 0),
            ],
            "a later read returns an older value than an earlier read",
        ),
        hist_json(
            "timed-out write seen late",
            &[
                h(1, Write, 0, 1_000, Timeout, 1),
                h(2, Read, 2_000, 2_010, Ok, 0),
                h(2, Read, 5_000, 5_010, Ok, 1),
            ],
            "a timeout is an unknown outcome: the write may take effect any time later",
        ),
    ];

    let mut runs = Vec::new();
    for (name, mode) in [
        ("QUORUM, no read repair", ReadRepair::Off),
        ("QUORUM, blocking read repair", ReadRepair::Blocking),
    ] {
        let mut c = Cluster::new(ClusterConfig {
            read_repair: mode,
            hints: false,
            ..quiet()
        });
        let mut results = Vec::new();
        results.push((
            "setup",
            c.exec(Request::put(9, 0, "x", "v1", Cl::All).via(0)),
        ));
        // a0 is cut off for 2 ms: the write reaches a0 only.
        c.partition(vec![0, 1, 1, 1, 1]);
        let wid = c.submit(Request::put(1, 0, "x", "v2", Cl::Quorum).via(0));
        c.advance(2);
        c.heal();
        let r1 = c.exec(Request::get(2, 0, "x", Cl::Quorum).via(0));
        // Then a0 crashes before the write reached anyone else.
        c.set_crashed(0, true);
        let r2 = c.exec(Request::get(3, 0, "x", Cl::Quorum).via(1));
        c.advance(1_500);
        let w = c
            .take_done()
            .into_iter()
            .find(|r| r.id == wid)
            .expect("write answered");
        results.push(("client 1: write v2", w));
        results.push(("client 2: read", r1));
        results.push(("client 3: read", r2));
        let history: Vec<HOp> = results
            .iter()
            .filter_map(|(_, r)| HOp::from_result(r))
            .collect();
        let verdict = check_linearizable(&history, 100_000);
        // The same history if a timeout were (wrongly) taken as a failure.
        let wrong: Vec<HOp> = history
            .iter()
            .cloned()
            .map(|mut o| {
                if o.outcome == Outcome::Timeout {
                    o.outcome = Outcome::Unavailable;
                }
                o
            })
            .collect();
        let wrong = check_linearizable(&wrong, 100_000);
        runs.push(json!({
            "name": name,
            "ops": results.iter().map(|(who, r)| op_json(&c, who, r)).collect::<Vec<_>>(),
            "linearizable": verdict.linearizable(),
            "violations": verdict.violations,
            "if_timeouts_were_failures": {"linearizable": wrong.linearizable(), "violations": wrong.violations},
            "replicas_repaired_by_first_read": results[2].1.repaired,
        }));
    }
    json!({"histories": histories, "cluster_runs": runs})
}

// ---------------------------------------------------------------------------
// 3. Session guarantees
// ---------------------------------------------------------------------------

fn session_case(tokens: bool, case: &str) -> (Vec<(String, OpResult)>, Cluster) {
    let mut c = Cluster::new(quiet());
    let mut out: Vec<(String, OpResult)> = Vec::new();
    let mut push = |who: &str, r: OpResult| out.push((who.to_string(), r));
    match case {
        "read_your_writes" => {
            // b0 -> b1 is slow; the client writes through b0, then its next
            // request lands on b1.
            c.net.set_link_delay(3, 4, 300_000);
            let mut s = Session::new(1, 1, false);
            let w = c.exec(s.put("profile", "new name", Cl::One).via(3));
            s.observe(&w);
            push("client: write via b0", w);
            let req = if tokens {
                s.get("profile", Cl::One)
            } else {
                Request::get(1, 1, "profile", Cl::One)
            };
            push("client: read via b1", c.exec(req.via(4)));
        }
        "monotonic_reads" => {
            let mut s = Session::new(1, 0, false);
            c.exec(Request::put(9, 0, "score", "1", Cl::All).via(0));
            c.exec(Request::put(9, 0, "score", "2", Cl::One).via(0));
            let r1 = c.exec(s.get("score", Cl::One).via(1));
            s.observe(&r1);
            push("client: read via a1", r1);
            // The next request goes to eu-west (geo-DNS moved the client).
            let req = if tokens {
                s.get("score", Cl::One)
            } else {
                Request::get(1, 0, "score", Cl::One)
            };
            push("client: read via b0", c.exec(req.via(3)));
        }
        _ => {
            // Alice posts a photo, then a comment about it; the photo's
            // replication to eu-west is delayed.
            c.net.set_link_delay(0, 3, 500_000);
            c.net.set_link_delay(0, 4, 500_000);
            let mut alice = Session::new(1, 0, true);
            let mut bob = Session::new(2, 1, true);
            let w1 = c.exec(alice.put("photo", "beach.jpg", Cl::One).via(0));
            alice.observe(&w1);
            push("alice: write photo via a0", w1);
            c.net.set_link_delay(0, 3, 0);
            c.net.set_link_delay(0, 4, 0);
            let w2 = c.exec(alice.put("post", "look at my photo", Cl::One).via(0));
            alice.observe(&w2);
            push("alice: write post via a0", w2);
            c.advance(100);
            let r1 = c.exec(
                if tokens {
                    bob.get("post", Cl::One)
                } else {
                    Request::get(2, 1, "post", Cl::One)
                }
                .via(3),
            );
            bob.observe(&r1);
            push("bob: read post via b0", r1);
            let req = if tokens {
                bob.get("photo", Cl::One)
            } else {
                Request::get(2, 1, "photo", Cl::One)
            };
            push("bob: read photo via b0", c.exec(req.via(3)));
        }
    }
    (out, c)
}

/// Read-your-writes, monotonic reads and causal anomalies at ONE, then the
/// same scripts with a session token; and what the token costs during a
/// partition.
pub fn sessions() -> Value {
    let mut cases = Vec::new();
    for case in ["read_your_writes", "monotonic_reads", "causal"] {
        let mut v = json!({"case": case});
        for tokens in [false, true] {
            let (ops, c) = session_case(tokens, case);
            let history: Vec<HOp> = ops
                .iter()
                .filter_map(|(_, r)| HOp::from_result(r))
                .collect();
            let chk = check_sessions(&history);
            let last = &ops.last().expect("ops").1;
            v[if tokens { "with_token" } else { "plain" }] = json!({
                "ops": ops.iter().map(|(w, r)| op_json(&c, w, r)).collect::<Vec<_>>(),
                "violations": {
                    "read_your_writes": chk.read_your_writes,
                    "monotonic_reads": chk.monotonic_reads,
                    "causal": chk.causal,
                },
                "last_read_ms": ms(last.latency_us()),
            });
        }
        cases.push(v);
    }
    // The price: a token can make a read unavailable during a partition.
    let mut price = Vec::new();
    for tokens in [false, true] {
        let mut c = Cluster::new(quiet());
        let mut s = Session::new(1, 0, false);
        c.partition_regions();
        c.advance(1_500);
        let w = c.exec(s.put("cart", "3 items", Cl::LocalQuorum).via(0));
        s.observe(&w);
        let req = if tokens {
            s.get("cart", Cl::One)
        } else {
            Request::get(1, 0, "cart", Cl::One)
        };
        let r = c.exec(req.via(3));
        price.push(json!({
            "token": tokens,
            "outcome": r.outcome.as_str(),
            "value": r.value(),
            "latency_ms": ms(r.latency_us()),
        }));
    }
    json!({
        "cases": cases,
        "during_partition_client_moved_to_eu_west": price,
    })
}

// ---------------------------------------------------------------------------
// 4. CAP: CP refuses, AP diverges; LWW vs siblings vs CRDTs; PACELC
// ---------------------------------------------------------------------------

struct CapVariant {
    name: &'static str,
    cl: Cl,
    resolution: Resolution,
    crdt: bool,
}

fn cap_run(v: &CapVariant) -> Value {
    let mut c = Cluster::new(ClusterConfig {
        resolution: v.resolution,
        ..ClusterConfig::two_regions()
    });
    // Before the partition: likes = 100, cart = {eggs, milk}.
    if v.crdt {
        c.exec(Request::crdt(9, 0, "likes", CrdtOp::Incr(100), Cl::All));
        c.exec(Request::crdt(
            9,
            0,
            "cart",
            CrdtOp::Add("milk".into()),
            Cl::All,
        ));
        c.exec(Request::crdt(
            9,
            0,
            "cart",
            CrdtOp::Add("eggs".into()),
            Cl::All,
        ));
    } else {
        c.exec(Request::put(9, 0, "likes", "100", Cl::All));
        c.exec(Request::put(9, 0, "cart", "eggs,milk", Cl::All));
    }
    c.advance(100);
    c.partition_regions();
    let start = c.now();
    c.advance(1_500);
    // Each side: increments (read-modify-write, or a CRDT increment) and a
    // cart change, interleaved in time.
    let mut accepted = [0u64; 2];
    let mut refused = [0u64; 2];
    let mut acked_incr = 0u64;
    let incs = [30u64, 20];
    for step in 0..30u64 {
        for side in 0..2usize {
            if step >= incs[side] {
                continue;
            }
            let client = 1 + side as u64;
            let via = if side == 0 { 0 } else { 3 };
            let ok = if v.crdt {
                c.exec(Request::crdt(client, side, "likes", CrdtOp::Incr(1), v.cl).via(via))
                    .ok()
            } else {
                let r = c.exec(Request::get(client, side, "likes", v.cl).via(via));
                if r.ok() {
                    let n: u64 = r.value().and_then(|s| s.parse().ok()).unwrap_or(0);
                    let w = c.exec(
                        Request::put(client, side, "likes", &(n + 1).to_string(), v.cl)
                            .via(via)
                            .with_context(r.context()),
                    );
                    w.ok()
                } else {
                    false
                }
            };
            if ok {
                accepted[side] += 1;
                acked_incr += 1;
            } else {
                refused[side] += 1;
            }
            c.advance(100);
        }
    }
    // Cart: us-east removes milk and adds apple; eu-west adds cheese and
    // removes eggs.
    let cart_ops: [(usize, &str, bool); 4] = [
        (0, "milk", false),
        (1, "cheese", true),
        (0, "apple", true),
        (1, "eggs", false),
    ];
    for (side, item, add) in cart_ops {
        let client = 1 + side as u64;
        let via = if side == 0 { 0 } else { 3 };
        let ok = if v.crdt {
            let op = if add {
                CrdtOp::Add(item.into())
            } else {
                CrdtOp::Remove(item.into())
            };
            c.exec(Request::crdt(client, side, "cart", op, v.cl).via(via))
                .ok()
        } else {
            let r = c.exec(Request::get(client, side, "cart", v.cl).via(via));
            if r.ok() {
                let mut items: Vec<String> = r
                    .value()
                    .unwrap_or_default()
                    .split(',')
                    .filter(|s| !s.is_empty())
                    .map(String::from)
                    .collect();
                if add {
                    items.push(item.into());
                } else {
                    items.retain(|i| i != item);
                }
                items.sort();
                c.exec(
                    Request::put(client, side, "cart", &items.join(","), v.cl)
                        .via(via)
                        .with_context(r.context()),
                )
                .ok()
            } else {
                false
            }
        };
        if ok {
            accepted[side] += 1;
        } else {
            refused[side] += 1;
        }
        c.advance(100);
    }
    let elapsed = c.now() - start;
    c.advance(10_000u64.saturating_sub(elapsed / 1000));
    let divergent_at_heal = c.divergent_keys();
    c.heal();
    let healed_at = c.now();
    let mut converge_ms = None;
    for _ in 0..200 {
        c.advance(50);
        if c.divergent_keys().is_empty() {
            converge_ms = Some((c.now() - healed_at) / 1000);
            break;
        }
    }
    let likes = c.exec(Request::get(9, 0, "likes", Cl::All));
    let cart = c.exec(Request::get(9, 0, "cart", Cl::All));
    let siblings = |r: &OpResult| r.siblings();
    let total = accepted[0] + accepted[1] + refused[0] + refused[1];
    let mut out = json!({
        "name": v.name,
        "cl": v.cl.as_str(),
        "resolution": if v.crdt { "crdt" } else { v.resolution.as_str() },
        "accepted": {"us_east": accepted[0], "eu_west": accepted[1]},
        "refused": {"us_east": refused[0], "eu_west": refused[1]},
        "availability_pct": round_to(100.0 * (accepted[0] + accepted[1]) as f64 / total as f64, 1),
        "keys_divergent_at_heal": divergent_at_heal.len(),
        "converge_ms": converge_ms,
        "likes_siblings": siblings(&likes),
        "cart_siblings": siblings(&cart),
        "increments_acknowledged": acked_incr,
    });
    // What a reader ends up with.
    if v.crdt || v.resolution == Resolution::Lww {
        let likes_v: u64 = likes.value().and_then(|s| s.parse().ok()).unwrap_or(0);
        out["likes"] = json!(likes_v);
        out["lost_increments"] = json!((100 + acked_incr).saturating_sub(likes_v));
        out["cart"] = json!(cart.value());
    } else {
        // Siblings: the client must resolve. Taking the larger count loses
        // the other side's increments; adding them double counts the base.
        let counts: Vec<u64> = likes
            .siblings()
            .iter()
            .filter_map(|s| s.parse().ok())
            .collect();
        let max = counts.iter().copied().max().unwrap_or(0);
        let sum: u64 = counts.iter().sum();
        out["resolve_likes_by_max"] =
            json!({"value": max, "lost_increments": (100 + acked_incr).saturating_sub(max)});
        out["resolve_likes_by_sum"] =
            json!({"value": sum, "double_counted": sum.saturating_sub(100 + acked_incr)});
        let mut union: Vec<String> = cart
            .siblings()
            .iter()
            .flat_map(|s| s.split(',').map(String::from).collect::<Vec<_>>())
            .filter(|s| !s.is_empty())
            .collect();
        union.sort();
        union.dedup();
        let resurrected: Vec<&String> = union
            .iter()
            .filter(|i| *i == "milk" || *i == "eggs")
            .collect();
        out["resolve_cart_by_union"] =
            json!({"value": union.join(","), "removed_items_back": resurrected});
    }
    out
}

/// The partition from both sides: CP (QUORUM) refuses on the minority side,
/// AP (LOCAL_QUORUM) accepts on both and diverges; then how each conflict
/// strategy resolves the divergence. Also LWW losing a write to clock skew,
/// and the PACELC "else": latency per level with no partition.
pub fn cap() -> Value {
    let variants = [
        CapVariant {
            name: "CP: QUORUM, last writer wins",
            cl: Cl::Quorum,
            resolution: Resolution::Lww,
            crdt: false,
        },
        CapVariant {
            name: "AP: LOCAL_QUORUM, last writer wins",
            cl: Cl::LocalQuorum,
            resolution: Resolution::Lww,
            crdt: false,
        },
        CapVariant {
            name: "AP: LOCAL_QUORUM, vector clocks",
            cl: Cl::LocalQuorum,
            resolution: Resolution::VectorClock,
            crdt: false,
        },
        CapVariant {
            name: "AP: LOCAL_QUORUM, CRDTs",
            cl: Cl::LocalQuorum,
            resolution: Resolution::Lww,
            crdt: true,
        },
    ];
    let runs: Vec<Value> = variants.iter().map(cap_run).collect();

    // Last writer wins with a skewed clock: no partition at all.
    let mut c = Cluster::new(quiet());
    c.set_clock_skew(1, 50_000);
    let first = c.exec(Request::put(1, 0, "k", "first", Cl::Quorum).via(1));
    c.advance(10);
    let second = c.exec(Request::put(2, 0, "k", "second", Cl::Quorum).via(0));
    c.advance(100);
    let read = c.exec(Request::get(3, 0, "k", Cl::All));
    let skew = json!({
        "a1_clock_ahead_ms": 50,
        "first": {"via": "a1", "at_ms": ms(first.start_us), "timestamp_ms": ms(first.ts().micros), "outcome": first.outcome.as_str()},
        "second": {"via": "a0", "at_ms": ms(second.start_us), "timestamp_ms": ms(second.ts().micros), "outcome": second.outcome.as_str()},
        "read_after_both": read.value(),
        "later_write_lost": read.value().as_deref() == Some("first"),
    });

    // PACELC: with no partition, what each level costs from each region.
    let mut pacelc = Vec::new();
    for cl in Cl::EVERY {
        let mut row = json!({"cl": cl.as_str()});
        for region in 0..2usize {
            let mut c = Cluster::new(quiet());
            let h = cap_consistency_levels::metrics::Histogram::fine_us();
            let via = if region == 0 { [0, 1, 2] } else { [3, 4, 3] };
            for i in 0..200u64 {
                let key = format!("k{}", i % 20);
                let n = via[(i % 3) as usize];
                let r = if i % 2 == 0 {
                    c.exec(Request::put(1, region, &key, "v", cl).via(n))
                } else {
                    c.exec(Request::get(1, region, &key, cl).via(n))
                };
                h.observe(r.latency_us());
            }
            let (p50, _, p99) = h.percentiles();
            row[if region == 0 { "us_east" } else { "eu_west" }] =
                json!({"p50_ms": ms(p50), "p99_ms": ms(p99)});
        }
        pacelc.push(row);
    }
    json!({"partition_runs": runs, "lww_clock_skew": skew, "pacelc_else_latency": pacelc})
}

// ---------------------------------------------------------------------------
// 5. Sloppy quorum and hinted handoff
// ---------------------------------------------------------------------------

/// Dynamo's setting: one region, 6 nodes, N = 3, R = W = 2. A partition
/// cuts the key's three home replicas off from the client: a strict quorum
/// refuses, a sloppy one writes to fallbacks, a reader on the home side does
/// not see the write (R + W > N, still stale), and the fallbacks hand the
/// data back after the partition heals.
pub fn sloppy_quorum() -> Value {
    let mut out = Vec::new();
    for sloppy in [false, true] {
        let mut c = Cluster::new(ClusterConfig {
            sloppy,
            ..ClusterConfig::one_region(6, 3)
        });
        let key = "user:42";
        let home = c.ring().replicas(key);
        let others: Vec<usize> = (0..6).filter(|n| !home.contains(n)).collect();
        let w1 = c.exec(Request::put(1, 0, key, "v1", Cl::Quorum).via(others[0]));
        let groups: Vec<u32> = (0..6).map(|n| u32::from(home.contains(&n))).collect();
        c.partition(groups);
        c.advance(1_500);
        let w2 = c.exec(Request::put(1, 0, key, "v2", Cl::Quorum).via(others[0]));
        let same_side = c.exec(Request::get(1, 0, key, Cl::Quorum).via(others[1]));
        let home_side = c.exec(Request::get(2, 0, key, Cl::Quorum).via(home[0]));
        let held = c.pending_handoffs();
        c.advance(8_500);
        c.heal();
        let healed = c.now();
        let mut handed_off_ms = None;
        for _ in 0..100 {
            c.advance(100);
            if c.pending_handoffs() == 0
                && home.iter().all(|&n| {
                    c.replica_versions(n, key).first().map(|v| v.val.clone())
                        == Some(Val::Str("v2".into()))
                })
            {
                handed_off_ms = Some((c.now() - healed) / 1000);
                break;
            }
        }
        let after = c.exec(Request::get(2, 0, key, Cl::Quorum).via(home[0]));
        let names = |ns: &[usize]| ns.iter().map(|&n| c.node_name(n)).collect::<Vec<_>>();
        out.push(json!({
            "sloppy": sloppy,
            "home_replicas": names(&home),
            "client_side": names(&others),
            "write_before_partition": w1.outcome.as_str(),
            "write_during_partition": {"outcome": w2.outcome.as_str(), "acks": w2.answered},
            "read_on_client_side": {"outcome": same_side.outcome.as_str(), "value": same_side.value()},
            "read_on_home_side": {"outcome": home_side.outcome.as_str(), "value": home_side.value()},
            "fallback_copies_held": held,
            "handed_off_ms_after_heal": if sloppy { json!(handed_off_ms) } else { Value::Null },
            "read_after_heal": after.value(),
            "handoffs": c.stats.handoffs,
        }));
    }
    json!({"n": 3, "r": 2, "w": 2, "nodes": 6, "runs": out})
}

// ---------------------------------------------------------------------------
// 6. Read repair and anti-entropy
// ---------------------------------------------------------------------------

/// Merkle trees on their own (10,000 keys, 25 differ, by tree depth), then
/// a replica that missed 500 writes repaired by read repair (the keys that
/// are read) and anti-entropy (all of them), and hints vs the hint window.
pub fn anti_entropy() -> Value {
    let keys: Vec<String> = (0..10_000).map(|i| format!("k{i}")).collect();
    let changed: Vec<usize> = (0..25).map(|i| (i * 397 + 11) % 10_000).collect();
    let mut by_depth = Vec::new();
    for depth in [4u32, 8, 10, 12, 16] {
        let a = MerkleTree::build(keys.iter().map(|k| (k.as_str(), hash_str(k))), depth);
        let b = MerkleTree::build(
            keys.iter()
                .enumerate()
                .map(|(i, k)| (k.as_str(), hash_str(k) ^ u64::from(changed.contains(&i)))),
            depth,
        );
        let (leaves, compared) = a.diff(&b);
        let leaves: BTreeSet<usize> = leaves.into_iter().collect();
        // Every key of a differing leaf goes over the wire: at least the one
        // that differs, however deep the tree is.
        let exchanged = keys
            .iter()
            .filter(|k| leaves.contains(&leaf_of(k, depth)))
            .count();
        by_depth.push(json!({
            "depth": depth,
            "leaves": 1u64 << depth,
            "differing_leaves": leaves.len(),
            "hashes_compared": compared,
            "keys_in_differing_leaves": exchanged,
        }));
    }

    // A replica (b1) misses 500 writes; then 100 of them are read.
    let mut repair = Vec::new();
    for (name, ae) in [
        ("read repair only", None),
        ("read repair + anti-entropy every 2 s", Some(2_000)),
    ] {
        let mut c = Cluster::new(ClusterConfig {
            hints: false,
            anti_entropy_ms: ae,
            ..ClusterConfig::two_regions()
        });
        c.set_crashed(4, true);
        for i in 0..500 {
            c.exec(Request::put(1, 0, &format!("item{i}"), "v1", Cl::Quorum));
        }
        c.set_crashed(4, false);
        let restarted = c.now();
        let mut converged_ms = None;
        c.advance(1_500);
        let before = c.divergent_keys().len();
        let zipf = Zipf::new(500, 1.0);
        let mut rng = cap_consistency_levels::rng::SplitMix64::new(5);
        for _ in 0..100 {
            let k = format!("item{}", zipf.sample(&mut rng) - 1);
            c.exec(Request::get(2, 1, &k, Cl::LocalQuorum).via(4));
            if converged_ms.is_none() && c.divergent_keys().is_empty() {
                converged_ms = Some((c.now() - restarted) / 1000);
            }
        }
        let after_reads = c.divergent_keys().len();
        let mut timeline = Vec::new();
        for step in 1..=20u64 {
            c.advance(1_000);
            let d = c.divergent_keys().len();
            timeline.push(json!({"t_s": step, "divergent": d}));
            if d == 0 && converged_ms.is_none() {
                converged_ms = Some((c.now() - restarted) / 1000);
            }
        }
        repair.push(json!({
            "name": name,
            "divergent_after_restart": before,
            "divergent_after_100_reads": after_reads,
            "repaired_by_read_repair": c.stats.repaired.get("blocking_read_repair").copied().unwrap_or(0) + c.stats.repaired.get("read_repair").copied().unwrap_or(0),
            "repaired_by_anti_entropy": c.stats.repaired.get("anti_entropy").copied().unwrap_or(0),
            "anti_entropy_sessions": c.stats.ae_sessions,
            "merkle_hashes_compared": c.stats.ae_hashes,
            "divergent_after_20_s": c.divergent_keys().len(),
            "converged_ms_after_restart": converged_ms,
            "timeline": timeline,
        }));
    }

    // Hints cover an outage shorter than the hint window (5 s), not a longer one.
    let mut hints = Vec::new();
    for down_s in [3u64, 8] {
        let mut c = Cluster::new(ClusterConfig {
            anti_entropy_ms: None,
            ..ClusterConfig::two_regions()
        });
        c.set_crashed(4, true);
        let mut i = 0;
        while c.now() < down_s * 1_000_000 {
            c.exec(Request::put(1, 0, &format!("item{i}"), "v1", Cl::Quorum));
            c.advance(20);
            i += 1;
        }
        c.set_crashed(4, false);
        c.advance(5_000);
        hints.push(json!({
            "down_s": down_s,
            "writes": i,
            "hints_stored": c.stats.hints_stored,
            "hints_skipped_window": c.stats.hints_skipped_window,
            "hints_delivered": c.stats.hints_delivered,
            "still_divergent": c.divergent_keys().len(),
        }));
    }
    json!({
        "merkle": {"keys": keys.len(), "differing_keys": changed.len(), "by_depth": by_depth},
        "replica_missed_500_writes": repair,
        "hint_window_5s": hints,
    })
}

// ---------------------------------------------------------------------------
// 7. The load test (also the scaling image's numbers)
// ---------------------------------------------------------------------------

fn report_json(r: &SimReport) -> Value {
    let lat = |t: (u64, u64, u64)| json!({"p50_ms": ms(t.0), "p95_ms": ms(t.1), "p99_ms": ms(t.2)});
    json!({
        "name": r.name,
        "cl": r.cl,
        "requests": r.requests,
        "ok": r.ok,
        "unavailable": r.unavailable,
        "timeouts": r.timeouts,
        "availability_pct": round_to(r.availability_pct(), 2),
        "partition_availability_pct": {
            "us_east": round_to(r.partition_availability_pct(0), 2),
            "eu_west": round_to(r.partition_availability_pct(1), 2),
        },
        "latency": lat(r.latency_us),
        "normal_latency": {"us_east": lat(r.normal_latency_by_region[0]), "eu_west": lat(r.normal_latency_by_region[1])},
        "linearizability": {
            "operations": r.lin.ops,
            "keys": r.lin.keys,
            "keys_violating": r.lin.keys_violating,
            "segments": r.lin.segments,
            "violations": r.lin.violations,
            "unknown": r.lin.unknown,
        },
        "reads_checked": r.sessions.reads,
        "stale_reads": r.sessions.stale_reads,
        "read_your_writes_violations": r.sessions.read_your_writes,
        "monotonic_read_violations": r.sessions.monotonic_reads,
        "causal_violations": r.sessions.causal,
        "increments_acked": r.increments_acked,
        "lost_updates": r.lost_updates,
        "divergent_keys_at_heal": r.divergent_at_heal,
        "repaired_after_heal": r.repaired_after_heal,
        "hints_stored": r.hints_stored,
        "hints_skipped_window": r.hints_skipped,
        "converge_ms": r.converge_ms,
        "divergent_at_end": r.divergent_at_end,
    })
}

/// Partitioning at a larger size: 12 nodes, 100,000 keys.
fn partitioning() -> Value {
    let region_of: Vec<usize> = (0..12).map(|i| usize::from(i >= 6)).collect();
    let ring = Ring::new(region_of, vec![3, 2], 16);
    let keys: Vec<String> = (0..100_000).map(|i| format!("k{i}")).collect();
    let even: Vec<(String, f64)> = keys.iter().map(|k| (k.clone(), 1.0)).collect();
    let load = load_by_node(&ring, &even);
    // Share of all copies held by each node, per region: us-east nodes
    // should hold 3/6 of the keys each (10% of the 5 copies per key),
    // eu-west nodes 2/6 (6.67%); vnodes leave some spread around that.
    let spread = |nodes: std::ops::Range<usize>, ideal: f64| {
        let l = &load[nodes];
        json!({
            "min": round_to(l.iter().cloned().fold(f64::MAX, f64::min), 2),
            "max": round_to(l.iter().cloned().fold(0.0, f64::max), 2),
            "ideal": round_to(ideal, 2),
        })
    };
    let mut grown = ring.clone();
    grown.add_node(0);
    let (moved, copies) = ring.moved(&grown, &keys);
    // Placement by hash mod (nodes in the region), for comparison.
    let modulo = |k: &str, m: u64| -> Vec<u64> {
        let h = hash_str(k);
        (0..3).map(|j| (h % m + j) % m).collect()
    };
    let mod_moved = keys.iter().filter(|k| modulo(k, 6) != modulo(k, 7)).count();
    // A Zipf workload and its hottest key.
    let zipf = Zipf::new(keys.len(), 1.1);
    let weighted: Vec<(String, f64)> = keys
        .iter()
        .enumerate()
        .map(|(i, k)| (k.clone(), zipf.prob(i + 1)))
        .collect();
    let zl = load_by_node(&ring, &weighted);
    let zmax = zl.iter().cloned().fold(0.0, f64::max);
    let mut split = weighted.clone();
    let hot = split.remove(0);
    for s in 0..8 {
        split.push((format!("{}#{s}", hot.0), hot.1 / 8.0));
    }
    let sl = load_by_node(&ring, &split);
    let smax = sl.iter().cloned().fold(0.0, f64::max);
    json!({
        "nodes": 12,
        "rf": {"us_east": 3, "eu_west": 2},
        "keys": keys.len(),
        "copies_per_node_pct": {"us_east": spread(0..6, 100.0 * 3.0 / 6.0 / 5.0), "eu_west": spread(6..12, 100.0 * 2.0 / 6.0 / 5.0)},
        "add_13th_node_us_east": {
            "keys_moved_pct": round_to(100.0 * moved as f64 / keys.len() as f64, 2),
            "ideal_moved_pct": round_to(100.0 * 3.0 / 7.0, 2),
            "copies_streamed": copies,
        },
        "hash_mod_6_to_7_us_east_moved_pct": round_to(100.0 * mod_moved as f64 / keys.len() as f64, 2),
        "zipf_1_1": {
            "hottest_key_share_pct": round_to(100.0 * hot.1, 2),
            "busiest_node_pct": round_to(zmax, 2),
            "busiest_node_pct_with_hot_key_split_8_ways": round_to(smax, 2),
        },
    })
}

/// The two-region simulation for every level, the retry storm, and
/// partitioning at 12 nodes.
pub fn loadtest() -> Value {
    let (w, reports) = run_standard();
    let ((wn, wr), (nn, nr)) = retry_storm();
    json!({
        "workload": {
            "regions": ["us-east", "eu-west"],
            "replicas": {"us_east": 3, "eu_west": 2},
            "clients_per_region": w.clients_per_region,
            "duration_ms": w.duration_ms,
            "partition_ms": [w.partition_ms.0, w.partition_ms.1],
            "register_keys": w.register_keys,
            "counter_keys": w.counter_keys,
            "zipf_s": w.zipf_s,
            "mix": {"read": w.read_share, "write": w.write_share, "increment": round_to(1.0 - w.read_share - w.write_share, 2)},
            "think_ms": w.think_ms,
            "roam_share": w.roam_share,
            "seed": w.seed,
        },
        "configs": reports.iter().map(report_json).collect::<Vec<_>>(),
        "retry_storm_quorum_eu_west_during_partition": {
            "with_backoff": {"requests": wn, "refused": wr},
            "without_backoff": {"requests": nn, "refused": nr},
        },
        "partitioning": partitioning(),
    })
}
