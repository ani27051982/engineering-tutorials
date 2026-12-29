//! Every endpoint over real HTTP.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{admin, call, get, lesson, put, req, start};
use multi_region_active_active::geo::{Strategy, UniqueMode};
use multi_region_active_active::http::send;
use std::thread;

#[test]
fn each_location_writes_and_reads_in_its_nearest_region() {
    let r = start(lesson(Strategy::Crdt));
    let a = r.addr();
    for (from, region) in [
        ("india", "ap-south"),
        ("europe", "eu-west"),
        ("us", "us-east"),
    ] {
        let (s, _, v) = put(a, &format!("/kv/user:{from}:bio?from={from}"), from);
        assert_eq!(s, 200, "{v}");
        assert_eq!(v["region"], region);
        assert_eq!(v["local"], true);
        assert!(v["latency_ms"].as_f64().unwrap() < 20.0, "{v}");
        let (s, v) = get(a, &format!("/kv/user:{from}:bio?from={from}"));
        assert_eq!(s, 200);
        assert_eq!(v["value"], from);
    }
    // Not replicated yet: india does not see europe's write...
    let (s, _) = get(a, "/kv/user:europe:bio?from=india");
    assert_eq!(s, 404);
    // ...until the clock runs.
    admin(a, "/admin/clock/advance?ms=500");
    let (s, v) = get(a, "/kv/user:europe:bio?from=india");
    assert_eq!(s, 200);
    assert_eq!(v["value"], "europe");
    let (_, v) = get(a, "/regions");
    assert_eq!(v["converged"], true);
    assert_eq!(v["regions"][1]["applied"], "ap-south:1,eu-west:1,us-east:1");
}

#[test]
fn the_session_token_follows_the_user_between_regions() {
    let r = start(lesson(Strategy::Crdt));
    let a = r.addr();
    let mut tok = String::new();
    for i in 0..12 {
        let from = ["india", "europe", "us"][i % 3];
        let (s, t, v) = call(
            a,
            "PUT",
            &format!("/kv/user:7:step?from={from}"),
            &format!("s{i}"),
            Some(&tok).filter(|t| !t.is_empty()).map(|t| t.as_str()),
        );
        assert_eq!(s, 200, "{v}");
        tok = t;
        let next = ["india", "europe", "us"][(i + 1) % 3];
        let (s, t, v) = call(
            a,
            "GET",
            &format!("/kv/user:7:step?from={next}"),
            "",
            Some(&tok),
        );
        assert_eq!(s, 200, "{v}");
        assert_eq!(v["value"], format!("s{i}"), "read {i} from {next}");
        tok = t;
    }
}

#[test]
fn counters_sets_and_names_over_http() {
    let mut cfg = lesson(Strategy::Crdt);
    cfg.unique = UniqueMode::Majority;
    let r = start(cfg);
    let a = r.addr();
    for from in ["india", "europe", "us", "us"] {
        let (s, _, _) = call(
            a,
            "POST",
            &format!("/counters/post:1/incr?from={from}"),
            "",
            None,
        );
        assert_eq!(s, 200);
    }
    call(
        a,
        "POST",
        "/counters/post:1/incr?from=india&by=-1",
        "",
        None,
    );
    call(a, "POST", "/sets/post:1/add?elem=rust&from=india", "", None);
    call(a, "POST", "/sets/post:1/add?elem=geo&from=us", "", None);
    call(
        a,
        "POST",
        "/sets/post:1/remove?elem=rust&from=india",
        "",
        None,
    );
    admin(a, "/admin/clock/advance?ms=1000");
    for from in ["india", "europe", "us"] {
        let (_, v) = get(a, &format!("/counters/post:1?from={from}"));
        assert_eq!(v["value"], "3", "{from}");
        let (_, v) = get(a, &format!("/sets/post:1?from={from}"));
        assert_eq!(v["value"], "geo", "{from}");
    }
    // A register and a counter with the same name do not collide.
    let (s, _) = get(a, "/kv/post:1");
    assert_eq!(s, 404);
    let (s, _, v) = call(a, "POST", "/usernames/neo?user=asha&from=india", "", None);
    assert_eq!(s, 200, "{v}");
    let (s, _, v) = call(a, "POST", "/usernames/neo?user=ben&from=us", "", None);
    assert_eq!(s, 409, "{v}");
    assert_eq!(v["owner"], "asha");
    let (s, _, _) = call(a, "POST", "/usernames/neo?user=asha&from=europe", "", None);
    assert_eq!(s, 200);
    let (_, v) = get(a, "/usernames/neo?from=us");
    assert_eq!(v["value"], "asha");
}

#[test]
fn a_crash_fails_clients_over_and_back() {
    let r = start(lesson(Strategy::Crdt));
    let a = r.addr();
    put(a, "/kv/k?from=us", "v0");
    let v = admin(a, "/admin/crash?region=us-east");
    assert_eq!(v["up"].as_array().unwrap().len(), 2);
    let (s, _, v) = put(a, "/kv/k?from=us", "v1");
    assert_eq!(s, 200, "{v}");
    assert_eq!(v["region"], "eu-west");
    assert_eq!(v["attempts"], 2);
    admin(a, "/admin/clock/advance?ms=6000");
    let (s, _, v) = put(a, "/kv/k?from=us", "v2");
    assert_eq!(s, 200);
    assert_eq!(
        v["attempts"], 1,
        "the router knows: no more connect timeouts"
    );
    let (s, _, _) = req(a, "POST", "/admin/crash?region=us-east");
    assert_eq!(s, 409);
    let v = admin(a, "/admin/recover?region=us-east");
    assert_eq!(v["stranded_writes"], 0);
    admin(a, "/admin/clock/advance?ms=8000");
    let (_, v) = get(a, "/kv/k?from=us");
    assert_eq!(v["region"], "us-east");
    assert_eq!(v["value"], "v2");
    let (_, v) = get(a, "/regions");
    assert_eq!(v["converged"], true);
    assert_eq!(v["regions"][2]["in_rotation"], true);
}

#[test]
fn a_partition_keeps_both_sides_writing_and_heals() {
    let r = start(lesson(Strategy::Crdt));
    let a = r.addr();
    let v = admin(a, "/admin/partition?isolate=us-east");
    assert_eq!(v["partitioned"], true);
    for i in 0..5 {
        call(a, "POST", "/counters/likes/incr?from=us", "", None);
        call(a, "POST", "/counters/likes/incr?from=india", "", None);
        put(a, &format!("/kv/us:{i}?from=us"), "u");
    }
    admin(a, "/admin/clock/advance?ms=2000");
    let (_, v) = get(a, "/counters/likes?from=india");
    assert_eq!(
        v["value"], "5",
        "the other side's increments have not arrived"
    );
    let (_, v) = get(a, "/regions");
    assert_eq!(v["regions"][0]["inbound"][1]["backlog"], 10);
    admin(a, "/admin/heal");
    admin(a, "/admin/clock/advance?ms=2000");
    for from in ["india", "europe", "us"] {
        let (_, v) = get(a, &format!("/counters/likes?from={from}"));
        assert_eq!(v["value"], "10");
    }
    let (_, v) = get(a, "/regions");
    assert_eq!(v["converged"], true);
}

#[test]
fn a_safe_home_move_over_http() {
    let r = start(lesson(Strategy::Home));
    let a = r.addr();
    let v = admin(a, "/admin/move?group=user:42&to=us-east");
    let start_home = v["home"].clone();
    let (s, _, v) = put(a, "/kv/user:42:city?from=us", "new york");
    assert_eq!(s, 200, "{v}");
    assert_eq!(v["executed_at"], start_home);
    // The user flies to India right after writing: the move must wait for
    // that write to reach ap-south.
    let v = admin(a, "/admin/move?group=user:42&to=ap-south");
    assert_eq!(v["moving"], true);
    let (s, _, v) = put(a, "/kv/user:42:city?from=india", "mumbai");
    assert_eq!(s, 200, "{v}");
    assert_eq!(v["executed_at"], "ap-south");
    assert_eq!(v["local"], false, "it waited for the move");
    admin(a, "/admin/clock/advance?ms=1000");
    for from in ["india", "europe", "us"] {
        let (_, v) = get(a, &format!("/kv/user:42:city?from={from}"));
        assert_eq!(v["value"], "mumbai");
    }
}

#[test]
fn concurrent_clients_on_one_service() {
    let r = start(lesson(Strategy::Crdt));
    let a = r.addr();
    let handles: Vec<_> = (0..6)
        .map(|c| {
            thread::spawn(move || {
                for i in 0..50 {
                    let from = ["india", "europe", "us"][(c + i) % 3];
                    let (s, _, _) = send(
                        a,
                        "POST",
                        &format!("/counters/hot/incr?from={from}"),
                        &[],
                        "",
                    )
                    .expect("request");
                    assert_eq!(s, 200);
                }
            })
        })
        .collect();
    for h in handles {
        h.join().unwrap();
    }
    admin(a, "/admin/clock/advance?ms=1000");
    let (_, v) = get(a, "/counters/hot?from=europe");
    assert_eq!(v["value"], "300");
}

#[test]
fn error_statuses() {
    let r = start(lesson(Strategy::Crdt));
    let a = r.addr();
    for (m, p, code) in [
        ("GET", "/kv/bad%20key", 400),
        ("GET", "/kv/k?from=moon", 400),
        ("GET", "/kv/k?region=moon", 400),
        ("DELETE", "/kv/k", 405),
        ("PUT", "/counters/k", 405),
        ("POST", "/counters/k/incr?by=1e99", 400),
        ("POST", "/sets/k/add?elem=a,b", 400),
        ("POST", "/usernames/n?user=", 400),
        ("GET", "/admin/heal", 405),
        ("POST", "/admin/link?a=us-east&b=us-east", 400),
        ("POST", "/admin/link?a=us-east&b=eu-west&loss=2", 400),
        ("POST", "/admin/recover?region=us-east", 409),
        ("POST", "/admin/clock/advance?ms=999999999", 400),
        ("GET", "/nothing", 404),
    ] {
        let (s, _, b) = req(a, m, p);
        assert_eq!(s, code, "{m} {p}: {b}");
        assert!(b.contains("\"error\""), "{b}");
    }
    let (s, _, _) = send(a, "PUT", "/kv/k", &[], "").unwrap();
    assert_eq!(s, 400);
    let (s, _, _) = send(a, "GET", "/kv/k", &[("X-Session-Token", "mars:1")], "").unwrap();
    assert_eq!(s, 400);
    // The service answers the next request normally.
    let (s, _) = get(a, "/health");
    assert_eq!(s, 200);
}

#[test]
fn a_cut_off_writer_makes_the_token_read_fail_closed() {
    let r = start(lesson(Strategy::Crdt));
    let a = r.addr();
    admin(a, "/admin/partition?isolate=eu-west");
    let (_, tok, _) = put(a, "/kv/user:3:bio?from=europe", "fresh");
    let (s, _, v) = call(a, "GET", "/kv/user:3:bio?from=us", "", Some(&tok));
    assert_eq!(s, 504, "{v}");
    let (s, _) = get(a, "/kv/user:3:bio?from=us");
    assert_eq!(s, 404, "without the token the read answers, stale");
    admin(a, "/admin/heal");
    admin(a, "/admin/clock/advance?ms=2000");
    let (s, _, v) = call(a, "GET", "/kv/user:3:bio?from=us", "", Some(&tok));
    assert_eq!(s, 200);
    assert_eq!(v["value"], "fresh");
}

/// Bug: a claimed name is stored under a plain key, and /kv accepted that
/// key, so one PUT made somebody else the owner without any claim.
#[test]
fn a_name_cannot_be_taken_through_the_key_value_api() {
    let r = start(lesson(Strategy::Crdt));
    let a = r.addr();
    let (s, _, _) = call(a, "POST", "/usernames/neo?user=asha&from=india", "", None);
    assert_eq!(s, 200);
    for (m, p) in [
        ("PUT", "/kv/uname:neo"),
        ("GET", "/kv/uname:neo"),
        ("PUT", "/kv/uname%3Aneo"),
        ("POST", "/counters/uname:neo/incr"),
        ("POST", "/sets/uname:neo/add?elem=x"),
    ] {
        let (s, _, v) = call(a, m, p, "mallory", None);
        assert_eq!(s, 400, "{m} {p}: {v}");
    }
    admin(a, "/admin/clock/advance?ms=1000");
    for from in ["india", "europe", "us"] {
        let (_, v) = get(a, &format!("/usernames/neo?from={from}"));
        assert_eq!(v["value"], "asha", "{from}");
    }
}

/// Bug: a refused /admin/link had already changed the latency.
#[test]
fn a_refused_link_change_changes_nothing() {
    let r = start(lesson(Strategy::Crdt));
    let a = r.addr();
    let link = "/admin/link?a=us-east&b=eu-west";
    let (s, _, _) = req(a, "POST", &format!("{link}&latency_ms=9000&loss=7"));
    assert_eq!(s, 400);
    assert_eq!(admin(a, link)["one_way_ms"], 40.0);
    let v = admin(a, &format!("{link}&latency_ms=50&loss=0.5"));
    assert_eq!(
        (v["one_way_ms"].as_f64(), v["loss"].as_f64()),
        (Some(50.0), Some(0.5))
    );
}

/// Bug: names that are no group were "moved", and a move to a region that
/// is down was accepted.
#[test]
fn a_move_that_cannot_happen_is_refused() {
    let r = start(lesson(Strategy::Home));
    let a = r.addr();
    for g in [
        "user:42:cart",
        "user:",
        "shard:64",
        "shard:999",
        "uname:neo",
        "x",
    ] {
        let (s, _, b) = req(a, "POST", &format!("/admin/move?group={g}&to=eu-west"));
        assert_eq!(s, 400, "{g}: {b}");
    }
    let v = admin(a, "/admin/move?group=user:42&to=eu-west");
    assert_eq!(v["home"], "eu-west", "{v}");
    admin(a, "/admin/crash?region=us-east");
    let (s, _, b) = req(a, "POST", "/admin/move?group=user:42&to=us-east");
    assert_eq!(s, 409, "{b}");
    let (s, _, v) = put(a, "/kv/user:42:cart?from=europe", "1 item");
    assert_eq!(s, 200, "{v}");
}
