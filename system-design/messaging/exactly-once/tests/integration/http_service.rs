//! Every endpoint of the ledger service over real HTTP.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{balance, body, get_json, header, pay, req, start};
use exactly_once::http::{MAX_CONNECTIONS, MAX_HEAD_BYTES};
use serde_json::json;
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpStream};
use std::thread;
use std::time::{Duration, Instant};

#[test]
fn health_and_unknown_paths() {
    let r = start();
    let (s, v) = get_json(r.addr(), "/health");
    assert_eq!((s, v), (200, json!({"status": "ok"})));
    assert_eq!(req(r.addr(), "GET", "/nope").0, 404);
    assert_eq!(req(r.addr(), "DELETE", "/health").0, 405);
    let (s, h, _) = req(r.addr(), "GET", "/payments");
    assert_eq!((s, header(&h, "allow")), (405, Some("POST")));
}

#[test]
fn a_payment_is_applied_once_however_often_it_is_sent() {
    let r = start();
    let a = r.addr();
    let p1 = body("p-1", "acct-7", 500);
    let (s, h, v) = pay(a, Some("p-1"), &p1);
    assert_eq!(s, 201, "{v}");
    assert_eq!(v["status"], "applied");
    assert_eq!(v["balance_cents"], 500);
    assert!(v["charge_id"].as_str().unwrap().starts_with("ch_"));
    assert!(header(&h, "x-request-id").is_some());
    // Client retry with the same key: the stored answer.
    let (s, h, v2) = pay(a, Some("p-1"), &p1);
    assert_eq!((s, header(&h, "idempotent-replayed")), (200, Some("true")));
    assert_eq!(v2["status"], "replayed");
    assert_eq!(v2["charge_id"], v["charge_id"]);
    // No key: the payment id is the key.
    let (s, _, v3) = pay(a, None, &p1);
    assert_eq!((s, v3["status"].as_str()), (200, Some("replayed")));
    // Another device, another key, same payment id: the inbox stops it.
    let (s, _, v4) = pay(a, Some("device-2"), &p1);
    assert_eq!((s, v4["status"].as_str()), (200, Some("already_applied")));
    assert_eq!(v4["duplicates_caught"], json!({"inbox": 1}));
    // The key reused for a different body.
    let (s, _, v5) = pay(a, Some("p-1"), &body("p-1", "acct-7", 900));
    assert_eq!(s, 409, "{v5}");
    assert_eq!(balance(a, "acct-7"), 500);
    let (_, stats) = get_json(a, "/stats");
    assert_eq!(stats["card_charges"], 1);
    assert_eq!(stats["ledger_total_cents"], stats["card_charged_cents"]);
}

#[test]
fn each_fault_is_caught_by_its_layer() {
    let r = start();
    let a = r.addr();
    let (s, _, _) = req(a, "POST", "/admin/faults?lose_ack=1");
    assert_eq!(s, 200);
    let (_, _, v) = pay(a, None, &body("p-1", "acct-1", 100));
    assert_eq!(v["attempts"], 2);
    assert_eq!(v["duplicates_caught"], json!({"broker_sequence": 1}));
    req(a, "POST", "/admin/faults?card_timeout=1");
    let (_, _, v) = pay(a, None, &body("p-2", "acct-1", 100));
    assert_eq!(v["duplicates_caught"], json!({"card_key": 1}));
    req(a, "POST", "/admin/faults?crash_before_commit=1");
    let (_, _, v) = pay(a, None, &body("p-3", "acct-1", 100));
    assert_eq!(v["duplicates_caught"], json!({"inbox": 1}));
    assert_eq!(balance(a, "acct-1"), 300);
    let (_, stats) = get_json(a, "/stats");
    assert_eq!(stats["applied"], 3);
    assert_eq!(stats["sink_crashes"], 1);
    assert_eq!(stats["card_charged_cents"], 300);
}

#[test]
fn failover_rebalance_and_aborted_transactions() {
    let r = start();
    let a = r.addr();
    let (_, _, v) = pay(a, None, &body("p-1", "acct-1", 100));
    let part = v["partition"].as_u64().unwrap();
    let (_, _, b) = req(a, "POST", &format!("/admin/failover?partition={part}"));
    assert_eq!(b, format!("{{\"partition\":{part},\"records_lost\":0}}"));
    req(a, "POST", "/admin/faults?lose_ack=1");
    let (_, _, v) = pay(a, None, &body("p-2", "acct-1", 100));
    assert_eq!(
        v["duplicates_caught"],
        json!({"broker_sequence": 1}),
        "the new leader remembers sequences"
    );

    let (_, _, b) = req(a, "POST", "/admin/rebalance?consumers=3");
    let moved: serde_json::Value = serde_json::from_str(&b).unwrap();
    assert_eq!(moved["generation"], 2);
    assert!(!moved["moves"].as_array().unwrap().is_empty());
    let (_, parts) = get_json(a, "/partitions");
    assert_eq!(parts["partitions"].as_array().unwrap().len(), 4);
    assert_eq!(parts["partitions"][part as usize]["inbox_rows"], 2);
    assert_eq!(parts["partitions"][part as usize]["lag"], 0);

    let (s, _, b) = req(
        a,
        "POST",
        "/admin/aborted-txn?account=acct-1&amount_cents=999",
    );
    assert_eq!(s, 200, "{b}");
    assert_eq!(balance(a, "acct-1"), 200);
    let (_, ru) = get_json(a, &format!("/log/{part}?isolation=read_uncommitted"));
    let (_, rc) = get_json(a, &format!("/log/{part}?isolation=read_committed"));
    let kinds: Vec<&str> = ru["records"]
        .as_array()
        .unwrap()
        .iter()
        .map(|r| r["kind"].as_str().unwrap())
        .collect();
    assert_eq!(kinds, ["data", "data", "data", "abort_marker"]);
    assert_eq!(rc["records"].as_array().unwrap().len(), 2);
}

#[test]
fn concurrent_clients_sending_the_same_payment_charge_once() {
    let r = start();
    let a = r.addr();
    let handles: Vec<_> = (0..8)
        .map(|i| {
            thread::spawn(move || {
                let key = if i % 2 == 0 {
                    "p-9".to_string()
                } else {
                    format!("dev-{i}")
                };
                pay(a, Some(&key), &body("p-9", "acct-9", 700)).0
            })
        })
        .collect();
    let statuses: Vec<u16> = handles.into_iter().map(|h| h.join().unwrap()).collect();
    assert_eq!(
        statuses.iter().filter(|s| **s == 201).count(),
        1,
        "{statuses:?}"
    );
    assert_eq!(statuses.iter().filter(|s| **s == 200).count(), 7);
    assert_eq!(balance(a, "acct-9"), 700);
    let (_, stats) = get_json(a, "/stats");
    assert_eq!(stats["card_charges"], 1);
}

#[test]
fn bad_requests_get_clear_errors() {
    let r = start();
    let a = r.addr();
    let post = |b: &str| {
        exactly_once::http::send(a, "POST", "/payments", &[], b)
            .unwrap()
            .0
    };
    assert_eq!(post("{"), 400);
    assert_eq!(post(&body("p 1", "a", 1)), 422);
    assert_eq!(post(&body("p-1", "a", -5)), 422);
    assert_eq!(post(&body("p-1", "a", 100_000_001)), 422);
    assert_eq!(req(a, "GET", "/accounts/bad%20name").0, 400);
    assert_eq!(req(a, "GET", "/log/12").0, 404);
    assert_eq!(req(a, "GET", "/log/0?isolation=dirty").0, 400);
    assert_eq!(req(a, "POST", "/admin/faults?lose_ack=x").0, 400);
    assert_eq!(req(a, "POST", "/admin/rebalance?consumers=65").0, 400);
    assert_eq!(req(a, "POST", "/admin/failover").0, 400);
    assert_eq!(req(a, "POST", "/admin/reboot").0, 404);
}

#[test]
fn a_payment_id_belongs_to_one_payment() {
    let r = start();
    let a = r.addr();
    assert_eq!(pay(a, Some("k-1"), &body("p-1", "acct-1", 500)).0, 201);
    for (i, b) in [
        body("p-1", "acct-2", 100_000_000),
        body("p-1", "acct-3", 500),
        body("p-1", "acct-1", 900),
    ]
    .iter()
    .enumerate()
    {
        let (s, _, v) = pay(a, Some(&format!("other-{i}")), b);
        assert_eq!(s, 409, "{v}");
    }
    let (_, stats) = get_json(a, "/stats");
    assert_eq!(stats["ledger_total_cents"], 500);
    assert_eq!(stats["card_charged_cents"], 500);
    assert_eq!(stats["conflicts"], 3);
}

#[test]
fn a_partition_without_a_leader_answers_503_until_it_has_one() {
    let r = start();
    let a = r.addr();
    let (_, _, v) = pay(a, None, &body("p-1", "acct-1", 100));
    let part = v["partition"].as_u64().unwrap();
    let failover = |q: &str| req(a, "POST", &format!("/admin/failover?partition={part}{q}")).0;
    assert_eq!(failover("&refuse=101"), 400);
    assert_eq!(failover("&refuse=3"), 200);
    let p2 = body("p-2", "acct-1", 100);
    let (s, h, v) = pay(a, None, &p2);
    assert_eq!((s, header(&h, "retry-after")), (503, Some("1")), "{v}");
    assert_eq!(pay(a, None, &p2).0, 201, "the retry goes through");
    assert_eq!(pay(a, None, &body("p-3", "acct-1", 100)).0, 201);
    assert_eq!(balance(a, "acct-1"), 300);
}

/// Send raw bytes and return the status line of the answer.
fn raw(addr: SocketAddr, bytes: &[u8]) -> String {
    let mut s = TcpStream::connect(addr).unwrap();
    s.set_read_timeout(Some(Duration::from_secs(30))).unwrap();
    // The server may answer and close before it has everything.
    let _ = s.write_all(bytes);
    let mut out = Vec::new();
    let _ = s.read_to_end(&mut out);
    let text = String::from_utf8_lossy(&out);
    text.lines().next().unwrap_or("").to_string()
}

#[test]
fn unreadable_requests_get_an_answer_and_harm_nobody() {
    let r = start();
    let a = r.addr();
    let endless = vec![b'x'; 20 * MAX_HEAD_BYTES];
    let huge = b"POST /payments HTTP/1.1\r\nContent-Length: 9999999999\r\n\r\n{";
    let chunked = b"POST /payments HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n";
    for (bytes, status) in [
        (&endless[..], "431"),
        (&huge[..], "413"),
        (&chunked[..], "411"),
        (b"garbage\r\n\r\n", "400"),
    ] {
        let line = raw(a, bytes);
        assert_eq!(line.split(' ').nth(1), Some(status), "{line}");
    }
    assert_eq!(req(a, "GET", "/health").0, 200);
}

#[test]
fn open_connections_are_limited_and_free_their_place() {
    let r = start();
    let a = r.addr();
    let idle: Vec<TcpStream> = (0..MAX_CONNECTIONS)
        .map(|_| TcpStream::connect(a).unwrap())
        .collect();
    // Accepted in order, so this one is over the limit. It sends nothing:
    // the answer comes before any request is read.
    let line = raw(a, b"");
    assert_eq!(line.split(' ').nth(1), Some("503"), "{line}");
    drop(idle);
    let until = Instant::now() + Duration::from_secs(30);
    while exactly_once::http::send(a, "GET", "/health", &[], "")
        .map(|r| r.0)
        .ok()
        != Some(200)
    {
        assert!(Instant::now() < until, "the places never came back");
        thread::yield_now();
    }
}
