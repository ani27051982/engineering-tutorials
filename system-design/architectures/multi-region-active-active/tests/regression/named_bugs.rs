//! One test per bug that is easy to reintroduce. Each name says the bug.
//!
//! Author: Animesh Kumar Dubey

use crate::scenarios;
use multi_region_active_active::geo::{Config, Geo, Op, Outcome, Request, Strategy, UniqueMode};
use multi_region_active_active::hlc::Ts;
use multi_region_active_active::net::Net;
use multi_region_active_active::server::endpoint;
use multi_region_active_active::store::{Record, Reg, Store};

const INDIA: usize = 0;
const EUROPE: usize = 1;
const US: usize = 2;
const AP: usize = 0;
const EU: usize = 1;
const USE: usize = 2;

fn put(from: usize, key: &str, value: &str) -> Request {
    Request::new(
        from,
        Op::Put {
            key: key.into(),
            value: value.into(),
        },
    )
}

/// Bug: the LWW discard counter (the "silent lost updates" alert) counted
/// every ordinary overwrite of an older value, so it fired on a perfectly
/// healthy write path. Only a merge that throws away a newer-looking
/// concurrent value is a discard.
#[test]
fn regression_lww_discard_counted_on_normal_overwrite() {
    let mut g = Geo::new(Config::lesson(Strategy::Lww));
    g.advance(1_000_000);
    for i in 0..5 {
        g.call(put(US, "k", &format!("v{i}")));
        g.advance(500_000);
    }
    assert_eq!(g.stats().lww_discards, 0);
    let mut s = Store::new();
    let reg = |v: &str, w| {
        Record::Reg(Reg {
            value: Some(v.into()),
            ts: Ts {
                wall_us: w,
                logical: 0,
                region: 0,
            },
            seq: 1,
        })
    };
    let m = s.merge("x", &reg("old", 1));
    assert!(m.changed && !m.lww_discarded);
    let m = s.merge("x", &reg("new", 2));
    assert!(
        m.changed && !m.lww_discarded,
        "a newer write is not a discard"
    );
    let m = s.merge("x", &reg("stale", 1));
    assert!(!m.changed && m.lww_discarded, "an older different value is");
    // Two concurrent writes: exactly one is thrown away.
    g.submit(put(INDIA, "k", "india"));
    g.submit(put(US, "k", "us"));
    g.advance(2_000_000);
    assert_eq!(g.stats().lww_discards, 1);
}

/// Bug: after a home-strategy failover the fence covered every future
/// sequence number of the dead region, so once it recovered and took its
/// groups back, its new writes were discarded by every other region
/// (hundreds of divergent keys and lost increments in the load test). The
/// fence must cover only the writes it had not shipped at failover time.
#[test]
fn regression_fence_voids_writes_after_failback() {
    let mut g = Geo::new(Config::lesson(Strategy::Home));
    g.advance(1_000_000);
    g.assign_home("user:1", USE);
    g.call(put(US, "user:1:bio", "before"));
    g.advance(1_000_000);
    g.crash(USE);
    g.advance(6_000_000);
    assert_eq!(g.stats().failovers.len(), 1);
    assert_eq!(g.directory().group("user:1").home, EU);
    g.recover(USE);
    g.advance(5_000_000);
    g.start_move("user:1", USE);
    g.advance(1_000_000);
    assert_eq!(g.directory().group("user:1").home, USE);
    let r = g.call(put(US, "user:1:bio", "after failback"));
    assert_eq!(r.outcome, Outcome::Ok);
    assert_eq!(r.executed_at, Some(USE));
    g.advance(2_000_000);
    for region in 0..3 {
        assert_eq!(
            g.value(region, "user:1:bio").as_deref(),
            Some("after failback")
        );
    }
    assert_eq!(g.stats().fenced, 0);
    assert!(g.converged());
}

/// Bug: links delivered replication batches in a random order (jitter), a
/// receiver dropped every batch after a gap and waited a full retransmit
/// timeout, so the p99 replication lag in a healthy system was over a
/// second. Real replication streams run over ordered connections; the
/// lesson's links are FIFO.
#[test]
fn regression_replication_reorder_stalls_lag() {
    let mut net = Net::new(7);
    assert!(net.fifo);
    let mut last = 0;
    for t in 0..2_000u64 {
        let at = net.send(t * 100, EU, USE, 100).expect("no loss");
        assert!(at >= last, "message {t} overtook an earlier one");
        last = at;
    }
    let g = scenarios::replication();
    assert_eq!(g["steady"]["out_of_order_dropped"], 0);
    assert_eq!(g["steady"]["retransmits"], 0);
    assert!(
        g["non_fifo_links"]["out_of_order_dropped"]
            .as_u64()
            .unwrap()
            > 0
    );
}

/// Bug: the RPO of a crash was reported as every write no peer had
/// applied at the crash instant, but batches already on the wire still
/// land. Only writes that never left the region are at risk.
#[test]
fn regression_unreplicated_at_crash_counted_as_lost() {
    let mut g = Geo::new(Config::lesson(Strategy::Crdt));
    g.advance(1_000_000);
    let t0 = g.now_us();
    for i in 0..100u64 {
        g.run_until(t0 + i * 2_000);
        g.submit(put(US, &format!("k{i}"), "v"));
    }
    g.advance(20_000);
    let c = g.crash(USE);
    assert!(c.unreplicated > 0, "{c:?}");
    g.advance(1_000_000);
    assert_eq!(g.stranded(USE), (0, 0));
}

/// Bug: when a read's session wait ran out it was forwarded to the region
/// that wrote the missing data even when that region was unreachable, so
/// the read timed out although another reachable region had caught up.
#[test]
fn regression_session_forward_to_unreachable_writer() {
    let mut g = Geo::new(Config::lesson(Strategy::Crdt));
    g.advance(1_000_000);
    g.partition(&[EU], &[USE]);
    let w = g.call(put(EUROPE, "user:9:bio", "hi"));
    let r = g.call(
        Request::new(
            US,
            Op::Get {
                key: "user:9:bio".into(),
            },
        )
        .with_token(w.token),
    );
    assert_eq!(r.outcome, Outcome::Ok);
    assert_eq!(r.executed_at, Some(AP));
    assert_eq!(r.value.as_deref(), Some("hi"));
}

/// Bug: the load test reset a client's session token on any read while a
/// region was down, hiding read-your-writes violations and inflating the
/// reset count. A token is reset only after a read that failed.
#[test]
fn regression_session_token_reset_on_any_read() {
    let g = scenarios::loadtest();
    for c in g["configs"].as_array().unwrap() {
        if c["shed"] == 0 && c["strategy"] != "home" {
            assert_eq!(c["session_resets"], 0, "{}", c["name"]);
        }
        assert_eq!(c["ryw_violations"], 0, "{}", c["name"]);
    }
}

/// Bug: moving a user's home by flipping the directory at once let the
/// new home acknowledge a write before the old home's last write arrived;
/// with the old home's clock ahead, the late arrival won and the newer,
/// acknowledged write vanished. The safe move fences and waits.
#[test]
fn regression_naive_home_move_loses_acknowledged_write() {
    let g = scenarios::failover();
    let mv = g["user_move"].as_array().unwrap();
    assert_eq!(mv[0]["newest_write_survived"], false);
    assert_eq!(mv[0]["india_write"]["outcome"], "ok");
    assert_eq!(mv[1]["newest_write_survived"], true);
    for r in 0..3 {
        let name = ["ap-south", "eu-west", "us-east"][r];
        assert_eq!(mv[1]["final"][name], "mumbai");
    }
}

/// Bug: a majority claim counted a region's vote for a different name as
/// a vote for this one, so two users racing for one name could both be
/// told yes. Every name must end with exactly one acknowledged owner.
#[test]
fn regression_majority_claim_race_leaves_two_owners() {
    let mut cfg = Config::lesson(Strategy::Crdt);
    cfg.unique = UniqueMode::Majority;
    let mut g = Geo::new(cfg);
    g.advance(1_000_000);
    for i in 0..20 {
        for (from, user) in [(INDIA, "asha"), (US, "ben"), (EUROPE, "chen")] {
            g.submit(Request::new(
                from,
                Op::Claim {
                    name: format!("name{i}"),
                    user: user.into(),
                },
            ));
        }
    }
    g.advance(5_000_000);
    let done = g.take_completed();
    assert_eq!(done.len(), 60);
    for i in 0..20 {
        let key = format!("uname:name{i}");
        let winners: Vec<_> = done
            .iter()
            .filter(|r| r.key == key && r.outcome == Outcome::Ok)
            .collect();
        assert!(winners.len() <= 1, "{key}: {winners:?}");
        if let Some(w) = winners.first() {
            assert_eq!(g.value(AP, &key), w.value, "{key}");
        }
    }
    assert!(g.converged());
}

/// Bug: the HTTP request counter used the raw path as a label, so random
/// paths created unbounded time series.
#[test]
fn regression_unbounded_metric_labels_from_random_paths() {
    assert_eq!(endpoint("/kv/a"), "kv");
    assert_eq!(endpoint("/usernames/x"), "usernames");
    assert_eq!(endpoint("/x7f3a/../../etc"), "other");
    assert_eq!(endpoint("/"), "other");
}
