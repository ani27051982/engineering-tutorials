//! The worked examples. Each function builds the three regions on the
//! virtual clock, runs one story and returns what happened as JSON. The
//! same functions write the golden files (`make golden`), print the
//! examples (`make run-all`) and feed the README and the diagrams, so every
//! number in the lesson comes from here and a regression test notices when
//! one changes.
//!
//! | Name | Story |
//! |---|---|
//! | `routing` | latency-based and failover routing, health checks, a region crash seen by its clients, draining a region |
//! | `conflicts` | concurrent writes to one key: LWW on physical clocks vs hybrid logical clocks, counters and sets under LWW, CRDTs and home regions, split brain, the comparison table |
//! | `uniqueness` | globally unique usernames: local check, a single home, a majority of regions |
//! | `sessions` | read your writes when a user's requests bounce between regions |
//! | `failover` | planned evacuation, an unplanned crash with RPO and RTO, home failover with fencing, moving a user's home safely and naively, partitioning users by home region |
//! | `replication` | lag, backlog and catch-up after a partition, loss and retransmits, log truncation and Merkle anti-entropy, why links must be FIFO |
//! | `loadtest` | the 60 s load test with a region outage, capacity planning and bandwidth cost |
//!
//! Author: Animesh Kumar Dubey

#![allow(dead_code, clippy::needless_range_loop)]

use multi_region_active_active::capacity::{self, Deployment};
use multi_region_active_active::directory::{default_home, group_of};
use multi_region_active_active::geo::{
    Config, Geo, Op, OpResult, Outcome, Request, Strategy, UniqueMode,
};
use multi_region_active_active::hlc::ClockMode;
use multi_region_active_active::merkle::{bucket, MerkleTree};
use multi_region_active_active::net::{nearest, CLIENT_ONE_WAY_US, LOCATIONS, REGION_ONE_WAY_US};
use multi_region_active_active::rng::round_to;
use multi_region_active_active::router::Policy;
use multi_region_active_active::sim::{self, Pcts, SimReport, Workload};
use multi_region_active_active::store::{N, REGION_NAMES};
use serde_json::{json, Value};

/// Every example, in README order.
pub fn all() -> Vec<(&'static str, Value)> {
    vec![
        ("routing", routing()),
        ("conflicts", conflicts()),
        ("uniqueness", uniqueness()),
        ("sessions", sessions()),
        ("failover", failover()),
        ("replication", replication()),
        ("loadtest", loadtest()),
    ]
}

const INDIA: usize = 0;
const EUROPE: usize = 1;
const US: usize = 2;
const AP: usize = 0;
const EU: usize = 1;
const USE: usize = 2;

fn ms(us: u64) -> f64 {
    round_to(us as f64 / 1000.0, 2)
}

fn rn(r: Option<usize>) -> &'static str {
    r.map_or("none", |x| REGION_NAMES[x])
}

fn put(from: usize, key: &str, value: &str) -> Request {
    Request::new(
        from,
        Op::Put {
            key: key.into(),
            value: value.into(),
        },
    )
}

fn get(from: usize, key: &str) -> Request {
    Request::new(from, Op::Get { key: key.into() })
}

fn incr(from: usize, key: &str) -> Request {
    Request::new(
        from,
        Op::Incr {
            key: key.into(),
            by: 1,
        },
    )
}

fn claim(from: usize, name: &str, user: &str) -> Request {
    Request::new(
        from,
        Op::Claim {
            name: name.into(),
            user: user.into(),
        },
    )
}

/// One finished request as JSON.
fn op_json(r: &OpResult) -> Value {
    let mut v = json!({
        "from": LOCATIONS[r.from],
        "op": r.kind,
        "key": r.key,
        "outcome": r.outcome.as_str(),
        "region": rn(r.region),
        "executed_at": rn(r.executed_at),
        "attempts": r.attempts,
        "forwarded": r.forwarded,
        "latency_ms": ms(r.latency_us()),
        "detail": r.detail,
    });
    if let Some(x) = &r.value {
        v["value"] = json!(x);
    }
    if r.session_wait_us > 0 {
        v["session_wait_ms"] = json!(ms(r.session_wait_us));
    }
    v
}

fn values(g: &Geo, key: &str) -> Value {
    let mut m = serde_json::Map::new();
    for r in 0..N {
        m.insert(REGION_NAMES[r].into(), json!(g.value(r, key)));
    }
    Value::Object(m)
}

fn pcts_json(p: Pcts) -> Value {
    json!({"count": p.count, "p50_ms": ms(p.p50), "p95_ms": ms(p.p95), "p99_ms": ms(p.p99)})
}

fn median(v: &mut [u64]) -> u64 {
    if v.is_empty() {
        return 0;
    }
    v.sort_unstable();
    v[v.len() / 2]
}

/// Run every submitted request to completion (and a little longer).
fn drain_all(g: &mut Geo, max_us: u64) -> Vec<OpResult> {
    let end = g.now_us() + max_us;
    let mut out = Vec::new();
    while g.now_us() < end {
        g.advance(10_000);
        out.extend(g.take_completed());
        if g.in_flight() == 0 {
            break;
        }
    }
    out.sort_by_key(|r| r.id);
    out
}

/// A sample of what clients saw, compressed into runs of identical
/// (region, attempts) answers.
fn runs(samples: &[(u64, &OpResult)]) -> Vec<Value> {
    let mut out: Vec<Value> = Vec::new();
    let mut cur: Option<(String, u32, String, u64, u64, u64, u64)> = None;
    for (t, r) in samples {
        let key = (
            rn(r.region).to_string(),
            r.attempts,
            r.outcome.as_str().to_string(),
        );
        let lat = r.latency_us();
        match &mut cur {
            Some(c) if c.0 == key.0 && c.1 == key.1 && c.2 == key.2 => {
                c.4 = *t;
                c.5 = c.5.min(lat);
                c.6 = c.6.max(lat);
            }
            _ => {
                if let Some(c) = cur.take() {
                    out.push(run_json(&c));
                }
                cur = Some((key.0, key.1, key.2, *t, *t, lat, lat));
            }
        }
    }
    if let Some(c) = cur {
        out.push(run_json(&c));
    }
    out
}

fn run_json(c: &(String, u32, String, u64, u64, u64, u64)) -> Value {
    json!({
        "from_ms": ms(c.3), "to_ms": ms(c.4), "region": c.0, "attempts": c.1,
        "outcome": c.2, "latency_ms": [ms(c.5), ms(c.6)],
    })
}

// ---------------------------------------------------------------------------
// 1. Routing
// ---------------------------------------------------------------------------

/// Where each client goes and what it costs; what a crash looks like from
/// a client of the dead region; draining a region on purpose.
pub fn routing() -> Value {
    let rtt: Vec<Value> = (0..N)
        .map(|l| {
            let mut m = serde_json::Map::new();
            for r in 0..N {
                m.insert(
                    REGION_NAMES[r].into(),
                    json!(ms(2 * CLIENT_ONE_WAY_US[l][r])),
                );
            }
            json!({"location": LOCATIONS[l], "rtt_ms": m, "nearest": REGION_NAMES[nearest(l)]})
        })
        .collect();
    let region_rtt: Vec<Value> = (0..N)
        .flat_map(|a| {
            (a + 1..N).map(move |b| {
                json!({"a": REGION_NAMES[a], "b": REGION_NAMES[b], "rtt_ms": ms(2 * REGION_ONE_WAY_US[a][b])})
            })
        })
        .collect();

    // The two policies, one write from each location.
    let mut policies = Vec::new();
    for (name, policy) in [
        ("latency", Policy::Latency),
        (
            "failover (primary us-east)",
            Policy::Failover { primary: USE },
        ),
    ] {
        let mut cfg = Config::lesson(Strategy::Crdt);
        cfg.router.policy = policy;
        let mut g = Geo::new(cfg);
        let rows: Vec<Value> = (0..N)
            .map(|l| {
                let r = g.call(put(l, &format!("p:{l}"), "x"));
                json!({"from": LOCATIONS[l], "region": rn(r.region), "latency_ms": ms(r.latency_us())})
            })
            .collect();
        policies.push(json!({"policy": name, "writes": rows}));
    }

    // A crash seen by us clients: a write every 250 ms.
    let mut g = Geo::new(Config::lesson(Strategy::Crdt));
    g.advance(2_000_000);
    let t0 = g.now_us();
    g.crash(USE);
    let mut samples = Vec::new();
    let mut i = 0;
    while g.now_us() < t0 + 20_000_000 {
        let start = (t0 + i * 250_000).max(g.now_us());
        if start >= t0 + 20_000_000 {
            break;
        }
        if start >= t0 + 10_000_000 && !g.is_up(USE) {
            g.run_until(t0 + 10_000_000);
            g.recover(USE);
        }
        g.run_until(start);
        let r = g.call(put(US, &format!("t:{i}"), "x"));
        samples.push((r.start_us - t0, r));
        i += 1;
    }
    let refs: Vec<(u64, &OpResult)> = samples.iter().map(|(t, r)| (*t, r)).collect();
    let ch = &g.router().changes;
    let down_at = ch.iter().find(|c| c.1 == USE && !c.2).map(|c| c.0 - t0);
    let up_at = ch.iter().find(|c| c.1 == USE && c.2).map(|c| c.0 - t0);
    let last_timeout = samples
        .iter()
        .filter(|(_, r)| r.attempts > 1 && r.start_us < t0 + 10_000_000)
        .map(|(t, _)| *t)
        .max();
    let first_home = samples
        .iter()
        .find(|(t, r)| *t >= 10_000_000 && r.region == Some(USE))
        .map(|(t, _)| *t);
    let lat_down: Vec<u64> = samples
        .iter()
        .filter(|(_, r)| r.attempts > 1)
        .map(|(_, r)| r.latency_us())
        .collect();
    let crash = json!({
        "probe_interval_ms": 1000,
        "fail_after_probes": g.router().config().fail_after,
        "ok_after_probes": g.router().config().ok_after,
        "dns_ttl_ms": ms(g.router().config().dns_ttl_us),
        "connect_timeout_ms": ms(g.config().connect_timeout_us),
        "crash_at_ms": 0,
        "recover_at_ms": 10_000,
        "health_check_marked_down_ms": down_at.map(ms),
        "last_request_paying_a_timeout_ms": last_timeout.map(ms),
        "routing_rto_ms": last_timeout.map(|t| ms(t + 250_000)),
        "requests": samples.len(),
        "requests_paying_a_timeout": lat_down.len(),
        "latency_while_paying_ms": lat_down.first().map(|&x| ms(x)),
        "health_check_marked_up_ms": up_at.map(ms),
        "first_us_request_back_on_us_east_ms": first_home.map(ms),
        "timeline": runs(&refs),
    });

    // Draining eu-west: europe clients move at their next DNS lookup.
    let mut g = Geo::new(Config::lesson(Strategy::Crdt));
    g.advance(1_000_000);
    for k in 0..3 {
        g.call(put(EUROPE, &format!("warm:{k}"), "x"));
    }
    g.advance(2_500_000);
    let t0 = g.now_us();
    g.drain(EU);
    let mut samples = Vec::new();
    for i in 0..32u64 {
        g.run_until(t0 + i * 250_000);
        let r = g.call(put(EUROPE, &format!("d:{i}"), "x"));
        samples.push((r.start_us - t0, r));
    }
    let refs: Vec<(u64, &OpResult)> = samples.iter().map(|(t, r)| (*t, r)).collect();
    let last_on_eu = samples
        .iter()
        .filter(|(_, r)| r.region == Some(EU))
        .map(|(t, _)| *t)
        .max();
    g.advance(1_000_000);
    let backlog: u64 = (0..N).filter(|&p| p != EU).map(|p| g.backlog(EU, p)).sum();
    let drain = json!({
        "drained_at_ms": 0,
        "last_europe_request_on_eu_west_ms": last_on_eu.map(ms),
        "evacuation_ms": last_on_eu.map(|t| ms(t + 250_000)),
        "eu_west_backlog_1s_later": backlog,
        "failed_requests": samples.iter().filter(|(_, r)| !r.outcome.answered()).count(),
        "timeline": runs(&refs),
    });

    json!({
        "client_rtt": rtt,
        "region_rtt": region_rtt,
        "policies": policies,
        "us_east_crash_seen_from_us": crash,
        "drain_eu_west": drain,
    })
}

// ---------------------------------------------------------------------------
// 2. Conflicts
// ---------------------------------------------------------------------------

/// A causally later write loses to a skewed clock under physical LWW and
/// wins under hybrid logical clocks.
fn clock_skew(mode: ClockMode) -> Value {
    let mut cfg = Config::lesson(Strategy::Lww);
    cfg.clock = mode;
    cfg.skew_us[USE] = 500_000;
    let mut g = Geo::new(cfg);
    g.advance(1_000_000);
    let w1 = g.call(put(US, "user:7:bio", "v1 written in us-east"));
    g.advance(200_000);
    let seen = g.value(AP, "user:7:bio");
    let w2 = g.call(put(
        INDIA,
        "user:7:bio",
        "v2 written in ap-south after reading v1",
    ));
    g.advance(2_000_000);
    let lost =
        g.value(AP, "user:7:bio").as_deref() != Some("v2 written in ap-south after reading v1");
    json!({
        "clock": mode.as_str(),
        "us_east_clock_ahead_ms": 500,
        "write_1": op_json(&w1),
        "ap_south_saw_before_writing": seen,
        "write_2": op_json(&w2),
        "final": values(&g, "user:7:bio"),
        "later_write_lost": lost,
        "lww_discards": g.stats().lww_discards,
    })
}

/// Two locations write one register at the same instant.
fn concurrent_register() -> Value {
    let mut g = Geo::new(Config::lesson(Strategy::Lww));
    g.advance(1_000_000);
    g.submit(put(INDIA, "cart:9", "india's cart"));
    g.submit(put(US, "cart:9", "us's cart"));
    let res = drain_all(&mut g, 1_000_000);
    g.advance(1_000_000);
    let fin = g.value(AP, "cart:9");
    json!({
        "writes": res.iter().map(op_json).collect::<Vec<_>>(),
        "both_acknowledged": res.iter().all(|r| r.outcome == Outcome::Ok),
        "final": values(&g, "cart:9"),
        "silently_lost": res.iter().filter(|r| r.value != fin).map(|r| r.value.clone()).collect::<Vec<_>>(),
        "lww_discards": g.stats().lww_discards,
    })
}

/// Three locations like one post 50 times each, interleaved 10 ms apart.
fn counter_race(strategy: Strategy) -> Value {
    let mut g = Geo::new(Config::lesson(strategy));
    g.advance(1_000_000);
    let key = "post:1#likes";
    let t0 = g.now_us();
    let mut res = Vec::new();
    for round in 0..50u64 {
        g.run_until(t0 + round * 10_000);
        for l in 0..N {
            g.submit(incr(l, key));
        }
        res.extend(g.take_completed());
    }
    res.extend(drain_all(&mut g, 5_000_000));
    g.advance(2_000_000);
    let acked = res.iter().filter(|r| r.outcome == Outcome::Ok).count() as u64;
    let fin: u64 = g.value(AP, key).and_then(|v| v.parse().ok()).unwrap_or(0);
    let by_loc: Vec<Value> = (0..N)
        .map(|l| {
            let mut lat: Vec<u64> = res
                .iter()
                .filter(|r| r.from == l && r.outcome == Outcome::Ok)
                .map(|r| r.latency_us())
                .collect();
            json!({"from": LOCATIONS[l], "p50_ms": ms(median(&mut lat))})
        })
        .collect();
    let home = (strategy == Strategy::Home).then(|| REGION_NAMES[default_home(&group_of(key))]);
    json!({
        "strategy": strategy.as_str(),
        "home": home,
        "increments_sent": res.len(),
        "acknowledged": acked,
        "final_value": fin,
        "lost": acked.saturating_sub(fin),
        "converged": g.converged(),
        "write_latency": by_loc,
    })
}

/// Concurrent add and remove of one element; concurrent adds of two.
fn set_race(strategy: Strategy) -> Value {
    let mut g = Geo::new(Config::lesson(strategy));
    g.advance(1_000_000);
    let key = "post:1#tags";
    let add = |from, e: &str| {
        Request::new(
            from,
            Op::SetAdd {
                key: key.into(),
                elem: e.into(),
            },
        )
    };
    g.call(add(INDIA, "rust"));
    g.advance(1_000_000);
    // Concurrently: europe removes "rust", india adds it again, us adds
    // "geo" and india adds "crdt".
    g.submit(Request::new(
        EUROPE,
        Op::SetRemove {
            key: key.into(),
            elem: "rust".into(),
        },
    ));
    g.submit(add(INDIA, "rust"));
    g.submit(add(US, "geo"));
    g.submit(add(INDIA, "crdt"));
    let res = drain_all(&mut g, 2_000_000);
    g.advance(2_000_000);
    let fin = g.value(AP, key).unwrap_or_default();
    let has = |e: &str| fin.split(',').any(|x| x == e);
    let missing: Vec<&str> = ["rust", "geo", "crdt"]
        .into_iter()
        .filter(|e| !has(e))
        .collect();
    json!({
        "strategy": strategy.as_str(),
        "start": ["rust"],
        "concurrent": ["europe removes rust", "india adds rust again", "us adds geo", "india adds crdt"],
        "acknowledged": res.iter().filter(|r| r.outcome == Outcome::Ok).count(),
        "final": fin,
        "acknowledged_adds_missing": missing,
        "converged": g.converged(),
    })
}

/// us-east is cut off from the other two for 5 s while both sides write.
fn split_brain(strategy: Strategy) -> Value {
    let mut g = Geo::new(Config::lesson(strategy));
    g.advance(1_000_000);
    let counter = "post:2#likes";
    let reg = "cart:42";
    g.call(put(US, reg, "start"));
    g.advance(1_000_000);
    let t0 = g.now_us();
    g.partition(&[USE], &[AP, EU]);
    let mut res = Vec::new();
    for i in 0..20u64 {
        g.run_until(t0 + 200_000 + i * 200_000);
        g.submit(incr(US, counter));
        g.submit(incr(INDIA, counter));
        if i == 5 {
            g.submit(put(US, reg, "us side"));
        }
        if i == 6 {
            g.submit(put(INDIA, reg, "india side"));
        }
        res.extend(g.take_completed());
    }
    res.extend(drain_all(&mut g, 3_000_000));
    g.run_until(t0 + 5_000_000);
    g.heal();
    g.advance(3_000_000);
    let side = |l: usize| {
        let mine: Vec<&OpResult> = res.iter().filter(|r| r.from == l).collect();
        let ok = mine.iter().filter(|r| r.outcome == Outcome::Ok).count();
        json!({"requests": mine.len(), "acknowledged": ok,
               "availability_pct": round_to(100.0 * ok as f64 / mine.len().max(1) as f64, 1)})
    };
    let acked = res
        .iter()
        .filter(|r| r.kind == "incr" && r.outcome == Outcome::Ok)
        .count() as u64;
    let fin: u64 = g
        .value(AP, counter)
        .and_then(|v| v.parse().ok())
        .unwrap_or(0);
    let reg_acks: Vec<String> = res
        .iter()
        .filter(|r| r.kind == "put" && r.outcome == Outcome::Ok)
        .filter_map(|r| r.value.clone())
        .collect();
    let fin_reg = g.value(AP, reg);
    json!({
        "strategy": strategy.as_str(),
        "home_of_counter": (strategy == Strategy::Home).then(|| REGION_NAMES[default_home(&group_of(counter))]),
        "home_of_cart": (strategy == Strategy::Home).then(|| REGION_NAMES[default_home(&group_of(reg))]),
        "us_side": side(US),
        "india_side": side(INDIA),
        "increments_acknowledged": acked,
        "counter_after_heal": fin,
        "lost_increments": acked.saturating_sub(fin),
        "cart_writes_acknowledged": reg_acks,
        "cart_after_heal": fin_reg,
        "converged": g.converged(),
    })
}

/// LWW, CRDTs and home regions side by side.
pub fn conflicts() -> Value {
    let strategies = [Strategy::Lww, Strategy::Crdt, Strategy::Home];
    let counters: Vec<Value> = strategies.iter().map(|&s| counter_race(s)).collect();
    let sets: Vec<Value> = strategies.iter().map(|&s| set_race(s)).collect();
    let splits: Vec<Value> = strategies.iter().map(|&s| split_brain(s)).collect();
    let table: Vec<Value> = strategies
        .iter()
        .enumerate()
        .map(|(i, s)| {
            let c = &counters[i];
            let lat: Vec<f64> = c["write_latency"]
                .as_array()
                .map(|a| a.iter().map(|x| x["p50_ms"].as_f64().unwrap_or(0.0)).collect())
                .unwrap_or_default();
            let anomalies = match s {
                Strategy::Lww => "lost updates: concurrent increments and set adds silently dropped; a skewed clock can drop a causally later write (physical clocks)",
                Strategy::Crdt => "none for counters and sets; a register still needs a winner; reads are stale until replication",
                Strategy::Home => "none, writes are serialised at the home; the side without the home cannot write during a partition",
            };
            json!({
                "strategy": s.as_str(),
                "write_p50_ms_by_location": lat,
                "lost_increments_concurrent": c["lost"],
                "lost_increments_split_brain": splits[i]["lost_increments"],
                "set_adds_missing": sets[i]["acknowledged_adds_missing"].as_array().map_or(0, |a| a.len()),
                "minority_side_availability_pct": splits[i]["us_side"]["availability_pct"],
                "anomalies": anomalies,
            })
        })
        .collect();
    json!({
        "clock_skew": [clock_skew(ClockMode::Physical), clock_skew(ClockMode::Hybrid)],
        "concurrent_register_lww": concurrent_register(),
        "counters": counters,
        "sets": sets,
        "split_brain": splits,
        "comparison": table,
    })
}

// ---------------------------------------------------------------------------
// 3. Uniqueness
// ---------------------------------------------------------------------------

fn unique_mode(mode: UniqueMode) -> Value {
    let mk = || {
        let mut c = Config::lesson(Strategy::Crdt);
        c.unique = mode;
        Geo::new(c)
    };
    // Two users claim one name at the same instant.
    let mut g = mk();
    g.advance(1_000_000);
    g.submit(claim(INDIA, "neo", "asha"));
    g.submit(claim(US, "neo", "ben"));
    let race = drain_all(&mut g, 3_000_000);
    g.advance(2_000_000);
    let owner = g.value(AP, "uname:neo");
    let told_yes: Vec<&str> = race
        .iter()
        .filter(|r| r.outcome == Outcome::Ok)
        .map(|r| if r.from == INDIA { "asha" } else { "ben" })
        .collect();
    let broken = told_yes
        .iter()
        .filter(|u| owner.as_deref() != Some(**u))
        .count();
    // Latency of an uncontended claim from each location.
    let mut g = mk();
    g.advance(1_000_000);
    let lat: Vec<Value> = (0..N)
        .map(|l| {
            let mut v: Vec<u64> = (0..20)
                .map(|i| g.call(claim(l, &format!("n{l}x{i}"), "u")).latency_us())
                .collect();
            json!({"from": LOCATIONS[l], "p50_ms": ms(median(&mut v))})
        })
        .collect();
    // us-east down (after the health checks noticed).
    let mut g = mk();
    g.advance(1_000_000);
    g.crash(USE);
    g.advance(4_000_000);
    let names: Vec<String> = (0..30).map(|i| format!("d{i}")).collect();
    let down: Vec<OpResult> = names.iter().map(|n| g.call(claim(INDIA, n, "u"))).collect();
    let ok_down = down.iter().filter(|r| r.outcome == Outcome::Ok).count();
    // us-east cut off: its clients try to claim.
    let mut g = mk();
    g.advance(1_000_000);
    g.partition(&[USE], &[AP, EU]);
    let cut: Vec<OpResult> = (0..30)
        .map(|i| g.call(claim(US, &format!("c{i}"), "u")))
        .collect();
    let ok_cut = cut.iter().filter(|r| r.outcome == Outcome::Ok).count();
    let cut_lat: Vec<u64> = cut.iter().map(|r| r.latency_us()).collect();
    g.heal();
    g.advance(3_000_000);
    json!({
        "mode": mode.as_str(),
        "race": race.iter().map(op_json).collect::<Vec<_>>(),
        "owner_after_replication": owner,
        "users_told_yes": told_yes,
        "users_told_yes_who_lost_the_name": broken,
        "claim_latency": lat,
        "us_east_down_claims_from_india_ok": format!("{ok_down}/30"),
        "us_east_cut_off_claims_from_us_ok": format!("{ok_cut}/30"),
        "us_east_cut_off_claim_latency_ms": ms(cut_lat.iter().copied().max().unwrap_or(0)),
        "converged": g.converged(),
    })
}

/// Globally unique usernames three ways.
pub fn uniqueness() -> Value {
    json!({
        "modes": [
            unique_mode(UniqueMode::Local),
            unique_mode(UniqueMode::SingleHome),
            unique_mode(UniqueMode::Majority),
        ],
    })
}

// ---------------------------------------------------------------------------
// 4. Sessions
// ---------------------------------------------------------------------------

/// A user writes in Europe; the next request lands in the US.
pub fn sessions() -> Value {
    let mut g = Geo::new(Config::lesson(Strategy::Crdt));
    g.advance(1_000_000);
    let w = g.call(put(EUROPE, "user:5:bio", "v1"));
    let plain = g.call(get(US, "user:5:bio"));
    let tok = g.call(get(US, "user:5:bio").with_token(w.token));
    let cases_basic = json!({
        "write": op_json(&w),
        "token_after_write": w.token.to_string(),
        "read_from_us_without_token": op_json(&plain),
        "read_from_us_with_token": op_json(&tok),
    });

    // Monotonic reads: v1 is everywhere, v2 only in eu-west.
    g.advance(1_000_000);
    let w2 = g.call(put(EUROPE, "user:5:bio", "v2"));
    let r_eu = g.call(get(EUROPE, "user:5:bio").with_token(w2.token));
    let r_in_plain = g.call(get(INDIA, "user:5:bio"));
    let r_in_tok = g.call(get(INDIA, "user:5:bio").with_token(r_eu.token));
    let monotonic = json!({
        "read_in_europe": op_json(&r_eu),
        "then_india_without_token": op_json(&r_in_plain),
        "then_india_with_token": op_json(&r_in_tok),
        "went_back_in_time_without_token": r_in_plain.value.as_deref() == Some("v1"),
    });

    // eu-west and us-east cannot talk; ap-south still hears both. The
    // wait runs out and the read is forwarded to a region that has caught
    // up.
    let mut g = Geo::new(Config::lesson(Strategy::Crdt));
    g.advance(1_000_000);
    g.partition(&[EU], &[USE]);
    let w = g.call(put(EUROPE, "user:6:bio", "v1"));
    let fwd = g.call(get(US, "user:6:bio").with_token(w.token));
    // The same read without a token, in a copy of the run, so that it does
    // not shift the ones below.
    let mut h = Geo::new(Config::lesson(Strategy::Crdt));
    h.advance(1_000_000);
    h.partition(&[EU], &[USE]);
    h.call(put(EUROPE, "user:6:bio", "v1"));
    let no_token = h.call(get(US, "user:6:bio"));
    // eu-west cut off from both others: no region can prove it has the
    // write, so the read fails rather than answer stale.
    g.heal();
    g.advance(2_000_000);
    g.partition(&[EU], &[AP, USE]);
    let w = g.call(put(EUROPE, "user:6:bio", "v2"));
    let cut = g.call(get(US, "user:6:bio").with_token(w.token));
    let stale = g.call(get(US, "user:6:bio"));
    g.heal();
    g.advance(2_000_000);
    let after = g.call(get(US, "user:6:bio").with_token(w.token));
    json!({
        "session_wait_limit_ms": ms(g.config().session_wait_us),
        "bounce": cases_basic,
        "monotonic_reads": monotonic,
        "eu_west_us_east_link_cut": op_json(&fwd),
        "eu_west_us_east_link_cut_without_token": op_json(&no_token),
        "writer_region_cut_off_with_token": op_json(&cut),
        "writer_region_cut_off_without_token": op_json(&stale),
        "after_heal": op_json(&after),
        "token_bytes": "ap-south:0,eu-west:2,us-east:0".len(),
    })
}

// ---------------------------------------------------------------------------
// 5. Failover
// ---------------------------------------------------------------------------

/// Writes from the us every 10 ms; return the results.
fn us_writes(g: &mut Geo, from_us: u64, to_us: u64, prefix: &str) -> Vec<OpResult> {
    let mut out = Vec::new();
    let mut i = 0;
    let mut t = from_us;
    while t < to_us {
        g.run_until(t);
        g.submit(put(US, &format!("{prefix}:{i}"), &format!("v{i}")));
        out.extend(g.take_completed());
        i += 1;
        t += 10_000;
    }
    out
}

fn planned_evacuation() -> Value {
    let mut g = Geo::new(Config::lesson(Strategy::Crdt));
    g.advance(1_000_000);
    let w = g.now_us();
    us_writes(&mut g, w, w + 2_000_000, "w");
    let t0 = g.now_us();
    g.drain(USE);
    let mut res = us_writes(&mut g, t0, t0 + 8_000_000, "e");
    res.extend(drain_all(&mut g, 2_000_000));
    let last_on = res
        .iter()
        .filter(|r| r.region == Some(USE) && r.start_us >= t0)
        .map(|r| r.start_us - t0)
        .max();
    let backlog: u64 = (0..N)
        .filter(|&p| p != USE)
        .map(|p| g.backlog(USE, p))
        .sum();
    let c = g.crash(USE);
    g.advance(1_000_000);
    let (stranded, rpo) = g.stranded(USE);
    let failed = res.iter().filter(|r| !r.outcome.answered()).count();
    json!({
        "steps": ["drain us-east", "wait for clients to leave (DNS TTL) and the backlog to reach 0", "stop us-east"],
        "writes": res.len(),
        "failed_writes": failed,
        "last_write_on_us_east_ms": last_on.map(ms),
        "evacuation_ms": last_on.map(|t| ms(t + 10_000)),
        "backlog_when_stopped": backlog,
        "unreplicated_when_stopped": c.unreplicated,
        "stranded": stranded,
        "rpo_ms": ms(rpo),
        "rto_ms": 0,
    })
}

fn unplanned_crash() -> Value {
    let mut g = Geo::new(Config::lesson(Strategy::Crdt));
    g.advance(1_000_000);
    let t0 = g.now_us();
    // Healthy writes for 2 s, then us-east loses its links, 1 s later it
    // dies (the network often fails first).
    let mut res = us_writes(&mut g, t0, t0 + 2_000_000, "a");
    let lag_before: Vec<u64> = (0..N)
        .filter(|&p| p != USE)
        .map(|p| g.lag_us(USE, p))
        .collect();
    g.partition(&[USE], &[AP, EU]);
    res.extend(us_writes(&mut g, t0 + 2_000_000, t0 + 3_000_000, "b"));
    let backlog_at_crash = g.backlog(USE, EU);
    let lag_at_crash = g.lag_us(USE, EU);
    let c = g.crash(USE);
    g.heal();
    res.extend(us_writes(&mut g, t0 + 3_000_000, t0 + 13_000_000, "c"));
    let (stranded, rpo) = g.stranded(USE);
    let t_rec = g.now_us();
    g.recover(USE);
    res.extend(us_writes(&mut g, t_rec, t_rec + 6_000_000, "d"));
    res.extend(drain_all(&mut g, 2_000_000));
    g.advance(2_000_000);
    let ch = &g.router().changes;
    let detect = ch
        .iter()
        .find(|c| c.1 == USE && !c.2)
        .map(|x| x.0 - c.at_us);
    let back = ch.iter().find(|c| c.1 == USE && c.2).map(|x| x.0 - t_rec);
    let last_timeout = res
        .iter()
        .filter(|r| r.attempts > 1 && r.start_us < t_rec)
        .map(|r| r.start_us - c.at_us)
        .max();
    let catch_up = g.stats().catch_ups.iter().find(|x| x.0 == USE).map(|x| x.1);
    let during: Vec<&OpResult> = res
        .iter()
        .filter(|r| r.start_us >= c.at_us && r.start_us < t_rec)
        .collect();
    let answered = during.iter().filter(|r| r.outcome.answered()).count();
    json!({
        "replication_lag_before_ms": lag_before.iter().map(|&x| ms(x)).collect::<Vec<_>>(),
        "partitioned_before_crash_ms": 1000,
        "backlog_us_east_to_eu_west_at_crash": backlog_at_crash,
        "replication_lag_at_crash_ms": ms(lag_at_crash),
        "unreplicated_at_crash": c.unreplicated,
        "stranded_after_in_flight_landed": stranded,
        "rpo_if_region_lost_ms": ms(rpo),
        "rpo_if_disk_survives": 0,
        "detected_after_ms": detect.map(ms),
        "routing_rto_ms": last_timeout.map(|t| ms(t + 10_000)),
        "writes_during_outage": during.len(),
        "availability_during_outage_pct": round_to(100.0 * answered as f64 / during.len().max(1) as f64, 2),
        "catch_up_after_recovery_ms": catch_up.map(ms),
        "back_in_rotation_after_recovery_ms": back.map(ms),
        "converged": g.converged(),
    })
}

fn home_failover() -> Value {
    let mut g = Geo::new(Config::lesson(Strategy::Home));
    g.advance(1_000_000);
    // A user homed in us-east.
    g.assign_home("user:42", USE);
    let w1 = g.call(put(US, "user:42:cart", "1 item"));
    g.advance(1_000_000);
    g.partition(&[USE], &[AP, EU]);
    let w2 = g.call(put(US, "user:42:cart", "2 items"));
    g.advance(500_000);
    let c = g.crash(USE);
    g.heal();
    let t0 = g.now_us();
    let mut tries = Vec::new();
    for i in 0..12u64 {
        g.run_until(t0 + i * 500_000);
        let r = g.call(put(US, "user:42:cart", &format!("3 items ({i})")));
        tries.push((r.start_us - t0, r));
    }
    let refs: Vec<(u64, &OpResult)> = tries.iter().map(|(t, r)| (*t, r)).collect();
    let fo = g.stats().failovers.first().copied();
    let before_recover = g.value(EU, "user:42:cart");
    g.recover(USE);
    g.advance(3_000_000);
    json!({
        "write_before_partition": op_json(&w1),
        "write_during_partition_acknowledged": op_json(&w2),
        "crash_at_ms": 0,
        "failover_after_ms": fo.map(|f| ms(f.at_us - c.at_us)),
        "failover_to": fo.map(|f| REGION_NAMES[f.to]),
        "groups_failed_over": fo.map(|f| f.groups),
        "acknowledged_writes_fenced": fo.map(|f| f.void_writes),
        "rpo_ms": fo.map(|f| ms(f.rpo_us)),
        "writes_after_crash": runs(&refs),
        "cart_on_new_home_before_recovery": before_recover,
        "cart_after_recovery": values(&g, "user:42:cart"),
        "fenced_entries_discarded": g.stats().fenced,
        "converged": g.converged(),
    })
}

fn user_move(safe: bool) -> Value {
    let mut cfg = Config::lesson(Strategy::Home);
    cfg.skew_us[USE] = 50_000;
    cfg.clock = ClockMode::Physical;
    let mut g = Geo::new(cfg);
    g.advance(1_000_000);
    g.assign_home("user:42", USE);
    let w1 = g.call(put(US, "user:42:city", "new york"));
    // The user flies to India; the move starts right after their last
    // write in the us.
    let t0 = g.now_us();
    if safe {
        g.start_move("user:42", AP).expect("both homes are up");
    } else {
        g.naive_move("user:42", AP);
    }
    let mut tries = Vec::new();
    for i in 0..20u64 {
        g.run_until(t0 + i * 20_000);
        let r = g.call(put(INDIA, "user:42:city", "mumbai"));
        let ok = r.outcome == Outcome::Ok;
        tries.push(r);
        if ok {
            break;
        }
    }
    g.advance(2_000_000);
    let w2 = tries.last().cloned();
    let fin = g.value(AP, "user:42:city");
    json!({
        "mode": if safe { "safe (fence, wait for replication, flip)" } else { "naive (flip at once)" },
        "us_east_clock_ahead_ms": 50,
        "clock": "physical",
        "last_write_in_us": op_json(&w1),
        "india_attempts_until_accepted": tries.len(),
        "refused_while_moving": tries.iter().filter(|r| r.outcome != Outcome::Ok).count(),
        "india_write": w2.as_ref().map(op_json),
        "move_took_ms": g.stats().moves.first().map(|m| ms(m.1)),
        "final": values(&g, "user:42:city"),
        "newest_write_survived": fin.as_deref() == Some("mumbai"),
        "lww_discards": g.stats().lww_discards,
    })
}

fn partitioning_by_home() -> Value {
    let users = 30_000u64;
    let shares = [0.25, 0.35, 0.40];
    let mut g = Geo::new(Config::lesson(Strategy::Home));
    let mut by_region = [0u64; N];
    let mut india_users = Vec::new();
    for u in 0..users {
        let x = (multi_region_active_active::rng::hash_str(&format!("user-{u}")) % 10_000) as f64
            / 10_000.0;
        let loc = if x < shares[0] {
            0
        } else if x < shares[0] + shares[1] {
            1
        } else {
            2
        };
        by_region[nearest(loc)] += 1;
        g.assign_home(&format!("user:{u}"), nearest(loc));
        if loc == INDIA {
            india_users.push(u);
        }
    }
    // Write one profile per moving user so the moves have data to wait for.
    let movers: Vec<u64> = india_users
        .iter()
        .copied()
        .filter(|u| u % 20 == 0)
        .collect();
    for u in &movers {
        g.submit(put(INDIA, &format!("user:{u}:profile"), "p"));
    }
    drain_all(&mut g, 2_000_000);
    let t0 = g.now_us();
    for u in &movers {
        g.start_move(&format!("user:{u}"), EU)
            .expect("both homes are up");
    }
    g.advance(2_000_000);
    let moved = g.stats().moves.len();
    let mut took: Vec<u64> = g.stats().moves.iter().map(|m| m.1).collect();
    let after = g.directory().counts();
    let ap_eu_bytes = 1_500u64 * movers.len() as u64;
    json!({
        "users": users,
        "share": shares,
        "users_homed": {"ap-south": by_region[0], "eu-west": by_region[1], "us-east": by_region[2]},
        "rebalance": {
            "reason": "5% of india users relocate to europe",
            "users_moved": movers.len(),
            "moves_completed": moved,
            "move_p50_ms": ms(median(&mut took)),
            "started_at_ms": ms(t0),
            "groups_after": {"ap-south": after[0], "eu-west": after[1], "us-east": after[2]},
            "data_copied_bytes_at_1_5_kb_per_user": ap_eu_bytes,
        },
    })
}

/// Evacuation, crash, home failover, user moves, partitioning.
pub fn failover() -> Value {
    json!({
        "planned_evacuation": planned_evacuation(),
        "unplanned_crash": unplanned_crash(),
        "home_failover": home_failover(),
        "user_move": [user_move(false), user_move(true)],
        "partitioning": partitioning_by_home(),
    })
}

// ---------------------------------------------------------------------------
// 6. Replication
// ---------------------------------------------------------------------------

/// Writes from every location every 10 ms (300 writes/s) between `from`
/// and `to`.
fn steady_writes(g: &mut Geo, from: u64, to: u64, tag: &str) -> u64 {
    let mut t = from;
    let mut n = 0;
    while t < to {
        g.run_until(t);
        for l in 0..N {
            g.submit(put(l, &format!("{tag}:{}", n % 5_000), &format!("{n}")));
            n += 1;
        }
        g.take_completed();
        t += 10_000;
    }
    n
}

fn steady_lag(fifo: bool, loss: f64, retransmit_us: u64) -> Value {
    let mut cfg = Config::lesson(Strategy::Crdt);
    cfg.retransmit_us = retransmit_us;
    let mut g = Geo::new(cfg);
    g.net_mut().fifo = fifo;
    for a in 0..N {
        for b in 0..N {
            if a != b {
                g.net_mut().set_loss(a, b, loss);
            }
        }
    }
    g.advance(1_000_000);
    let t0 = g.now_us();
    let n = steady_writes(&mut g, t0, t0 + 10_000_000, "s");
    g.advance(3_000_000);
    let s = g.stats();
    let (p50, _, p99) = s.lag.percentiles();
    let max_backlog = s.max_backlog.iter().flatten().copied().max().unwrap_or(0);
    json!({
        "fifo_links": fifo,
        "loss": loss,
        "retransmit_timeout_ms": ms(retransmit_us),
        "writes": n,
        "lag_p50_ms": ms(p50),
        "lag_p99_ms": ms(p99),
        "lag_max_ms": ms(s.lag.max()),
        "max_backlog": max_backlog,
        "batches": s.repl_batches,
        "retransmits": s.retransmits,
        "out_of_order_dropped": s.gap_entries,
        "duplicates_ignored": s.dup_entries,
        "converged": g.converged(),
    })
}

fn partition_backlog(log_cap: usize) -> Value {
    let mut cfg = Config::lesson(Strategy::Crdt);
    cfg.log_cap = log_cap;
    let mut g = Geo::new(cfg);
    g.advance(1_000_000);
    let t0 = g.now_us();
    g.partition(&[USE], &[AP, EU]);
    let mut samples = Vec::new();
    let mut n = 0;
    for s in 0..10u64 {
        n += steady_writes(
            &mut g,
            t0 + s * 1_000_000,
            t0 + (s + 1) * 1_000_000,
            &format!("b{s}"),
        );
        samples.push(json!({"t_s": s + 1, "us_east_to_eu_west": g.backlog(USE, EU), "eu_west_to_us_east": g.backlog(EU, USE)}));
    }
    let backlog_at_heal = g.backlog(USE, EU);
    let log_len = g.log_len(USE);
    let ae_before = g.stats().ae_runs;
    let th = g.now_us();
    g.heal();
    let mut caught = None;
    for step in 1..=400u64 {
        g.advance(10_000);
        if caught.is_none() && (0..N).all(|a| (0..N).all(|b| a == b || g.backlog(a, b) == 0)) {
            caught = Some(step * 10_000);
            break;
        }
    }
    let _ = th;
    g.advance(1_000_000);
    let s = g.stats();
    json!({
        "log_cap": log_cap,
        "partition_s": 10,
        "writes": n,
        "backlog": samples,
        "backlog_at_heal": backlog_at_heal,
        "us_east_log_entries_kept": log_len,
        "log_truncated": (log_len as u64) < backlog_at_heal,
        "catch_up_ms": caught.map(ms),
        "anti_entropy_runs": s.ae_runs - ae_before,
        "anti_entropy": {
            "comparisons": s.ae_total.comparisons,
            "round_trips": s.ae_total.round_trips,
            "buckets_differing": s.ae_total.buckets,
            "keys_sent": s.ae_total.keys_sent,
            "keys_really_differing": s.ae_total.keys_differing,
            "keys_a_full_copy_would_send": s.ae_total.keys_total,
        },
        "converged": g.converged(),
    })
}

fn merkle_example() -> Value {
    let mut g = Geo::new(Config::lesson(Strategy::Crdt));
    g.advance(1_000_000);
    for i in 0..20_000 {
        g.submit(put(i % N, &format!("k{i}"), "v"));
        if i % 300 == 0 {
            g.advance(10_000);
            g.take_completed();
        }
    }
    drain_all(&mut g, 2_000_000);
    g.advance(2_000_000);
    // Seven writes reach ap-south only.
    g.partition(&[AP], &[EU, USE]);
    for i in 0..7 {
        g.call(put(INDIA, &format!("k{}", i * 2_857), "changed"));
    }
    let ta = MerkleTree::build(g.store(AP), 10);
    let tb = MerkleTree::build(g.store(EU), 10);
    let d = ta.diff(&tb);
    let in_buckets = |r: usize| {
        g.store(r)
            .iter()
            .filter(|(k, _)| d.buckets.contains(&bucket(k, 10)))
            .count()
    };
    json!({
        "keys_per_region": g.store(AP).len(),
        "keys_sent": in_buckets(AP) + in_buckets(EU),
        "depth": 10,
        "leaves": 1u64 << 10,
        "keys_differing": g.store(AP).differing_keys(g.store(EU)).len(),
        "node_comparisons": d.comparisons,
        "round_trips": d.round_trips,
        "leaf_buckets_differing": d.buckets.len(),
        "roots_equal_before": false,
        "full_compare_would_send_keys": g.store(AP).len() + g.store(EU).len(),
        "rtt_ap_south_eu_west_ms": ms(2 * REGION_ONE_WAY_US[AP][EU]),
        "duration_ms": ms(d.round_trips as u64 * 2 * REGION_ONE_WAY_US[AP][EU]),
    })
}

/// Lag, backlog, catch-up, loss, truncation and Merkle anti-entropy.
pub fn replication() -> Value {
    json!({
        "steady": steady_lag(true, 0.0, 1_000_000),
        "lossy_links_5pct": steady_lag(true, 0.05, 1_000_000),
        "lossy_links_5pct_rto_250ms": steady_lag(true, 0.05, 250_000),
        "non_fifo_links": steady_lag(false, 0.0, 1_000_000),
        "partition_10s": partition_backlog(1_000_000),
        "partition_10s_log_cap_500": partition_backlog(500),
        "merkle": merkle_example(),
    })
}

// ---------------------------------------------------------------------------
// 7. Load test, capacity and cost
// ---------------------------------------------------------------------------

fn report_json(r: &SimReport) -> Value {
    let av = |a: sim::Avail| json!({"requests": a.requests, "answered": a.answered, "pct": round_to(a.pct(), 2)});
    json!({
        "name": r.name,
        "strategy": r.strategy.as_str(),
        "workers": r.workers,
        "outcomes": r.outcomes,
        "availability": av(r.all),
        "before": av(r.before),
        "during_outage": av(r.during),
        "during_outage_us_clients": av(r.during_failed_region_clients),
        "after": av(r.after),
        "latency": pcts_json(r.latency),
        "local": pcts_json(r.local),
        "remote": pcts_json(r.remote),
        "writes": pcts_json(r.writes),
        "increments_acked": r.increments_acked,
        "lost_increments": r.lost_increments,
        "unacknowledged_increments_applied": r.unacked_increments,
        "ryw_violations": r.ryw_violations,
        "ryw_violations_stranded": r.ryw_violations_stranded,
        "session_resets": r.session_resets,
        "session_waits": r.session_waits,
        "replication_lag_normal": pcts_json(r.replication_lag_normal),
        "replication_lag": pcts_json(r.replication_lag),
        "max_backlog": r.max_backlog,
        "unreplicated_at_crash": r.unreplicated_at_crash,
        "stranded": r.stranded,
        "rpo_if_lost_ms": ms(r.rpo_if_lost_us),
        "fenced_writes": r.fenced_writes,
        "failover_rpo_ms": ms(r.failover_rpo_us),
        "detect_ms": ms(r.detect_us),
        "routing_rto_ms": ms(r.routing_rto_us),
        "connect_failures": r.connect_failures,
        "catch_up_ms": ms(r.catch_up_us),
        "failback_ms": ms(r.failback_us),
        "shed": r.shed,
        "served": r.served,
        "lww_discards": r.lww_discards,
        "cross_region_bytes": r.cross_region_bytes,
        "converged": r.converged,
        "divergent_keys": r.divergent_keys,
    })
}

fn capacity_json(d: &Deployment) -> Value {
    let p = capacity::plan(d);
    let regions: Vec<Value> = (0..N)
        .map(|r| {
            let x = &p.regions[r];
            json!({
                "region": REGION_NAMES[r],
                "own_peak_rps": x.own_rps,
                "worst_case_rps": x.worst_rps,
                "absorbs": x.absorbs.map(|l| LOCATIONS[l]),
                "nodes_sized_n": x.nodes_n,
                "nodes_sized_n_plus_1": x.nodes_n_plus_1,
                "normal_utilisation_pct": round_to(x.normal_util * 100.0, 1),
            })
        })
        .collect();
    json!({
        "peak_rps": d.peak_rps,
        "share": d.share,
        "write_fraction": d.write_fraction,
        "node_rps": d.node_rps,
        "target_utilisation": d.target_util,
        "regions": regions,
        "total_nodes_n": p.total_nodes_n,
        "total_nodes_n_plus_1": p.total_nodes_n_plus_1,
        "extra_for_n_plus_1_pct": round_to(100.0 * (p.total_nodes_n_plus_1 as f64 / p.total_nodes_n as f64 - 1.0), 1),
        "writes_per_s": p.writes_per_s,
        "replication_bytes_per_s": p.replication_bytes_per_s,
        "replication_gb_per_month": round_to(p.replication_gb_per_month, 1),
        "dollars_per_gb": d.dollars_per_gb,
        "replication_dollars_per_month": round_to(p.replication_dollars_per_month, 1),
        "storage_gb_per_region": round_to(p.storage_gb_per_region, 1),
    })
}

/// The load test (four configurations through a 20 s us-east outage),
/// capacity planning and bandwidth cost.
pub fn loadtest() -> Value {
    let w = Workload::standard();
    let configs: Vec<Value> = sim::standard_configs()
        .into_iter()
        .map(|(name, cfg)| report_json(&sim::run(name, cfg, &w)))
        .collect();
    let (start, end) = w.outage.map_or((0, 0), |o| (o.1, o.2));
    json!({
        "workload": {
            "duration_ms": ms(w.duration_us),
            "rate_per_s": w.rate_per_s,
            "share": w.share,
            "users": w.users,
            "user_zipf_s": w.user_zipf_s,
            "posts": w.posts,
            "post_zipf_s": w.post_zipf_s,
            "mix": {"read_profile": w.mix[0], "write_profile": w.mix[1], "like": w.mix[2], "read_likes": w.mix[3]},
            "roam": w.roam,
            "outage": {"region": "us-east", "start_ms": ms(start), "end_ms": ms(end)},
            "seed": w.seed,
        },
        "configs": configs,
        "capacity": capacity_json(&capacity::example()),
    })
}
