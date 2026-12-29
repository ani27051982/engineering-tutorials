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

/// The value of `key` in every region.
fn everywhere(g: &Geo, key: &str) -> Vec<Option<String>> {
    (0..3).map(|r| g.value(r, key)).collect()
}

fn all(v: &str) -> Vec<Option<String>> {
    vec![Some(v.to_string()); 3]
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
    g.start_move("user:1", USE).expect("both homes are up");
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
    let mut named = 0;
    for i in 0..20 {
        let key = format!("uname:name{i}");
        let winners: Vec<_> = done
            .iter()
            .filter(|r| r.key == key && r.outcome == Outcome::Ok)
            .collect();
        assert!(winners.len() <= 1, "{key}: {winners:?}");
        if let Some(w) = winners.first() {
            assert_eq!(g.value(AP, &key), w.value, "{key}");
            named += 1;
        }
    }
    // Refusing everybody would be safe and useless.
    assert!(named >= 1, "no claim ever succeeded");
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

/// Bug: the safe move waited only for the writes the old home had made
/// itself. After a second move the newest home could lack the writes made
/// in the first one, started from an old value and overwrote them
/// everywhere with a newer timestamp: acknowledged increments vanished.
#[test]
fn regression_second_home_move_forgets_the_writes_of_the_first_home() {
    let mut g = Geo::new(Config::lesson(Strategy::Home));
    g.advance(1_000_000);
    g.assign_home("user:1", AP);
    g.partition(&[AP], &[USE]);
    let key = "user:1:points";
    let mut acked = 0;
    let mut add = |g: &mut Geo, from: usize| {
        if g.call(incr(from, key)).outcome == Outcome::Ok {
            acked += 1;
        }
    };
    for _ in 0..4 {
        add(&mut g, INDIA);
    }
    let _ = g.start_move("user:1", EU);
    g.advance(1_000_000);
    assert_eq!(g.directory().group("user:1").home, EU);
    add(&mut g, EUROPE);
    let _ = g.start_move("user:1", USE);
    g.advance(1_000_000);
    assert_eq!(
        g.directory().group("user:1").home,
        EU,
        "us-east has not seen ap-south's writes"
    );
    add(&mut g, US);
    g.heal();
    g.advance(3_000_000);
    assert_eq!(g.directory().group("user:1").home, USE);
    add(&mut g, US);
    g.advance(2_000_000);
    assert_eq!(acked, 5 + 1, "refused while the move waits");
    assert_eq!(everywhere(&g, key), all(&acked.to_string()));
}

/// Bug: a failover fenced off everything the new home had not received,
/// also writes that had already reached the third region. They were
/// acknowledged, still existed, and stayed in that one region for ever.
#[test]
fn regression_failover_splits_the_write_only_the_third_region_has() {
    let mut g = Geo::new(Config::lesson(Strategy::Home));
    g.advance(1_000_000);
    g.assign_home("user:1", USE);
    g.call(put(US, "user:1:bio", "v1"));
    g.advance(1_000_000);
    g.partition(&[USE], &[EU]);
    assert_eq!(g.call(put(US, "user:1:bio", "v2")).outcome, Outcome::Ok);
    g.advance(500_000);
    assert_eq!(g.value(AP, "user:1:bio").as_deref(), Some("v2"));
    g.crash(USE);
    g.heal();
    g.advance(8_000_000);
    let f = g.stats().failovers[0];
    assert_eq!((f.to, f.void_writes), (EU, 0));
    assert_eq!(g.value(EU, "user:1:bio").as_deref(), Some("v2"));
    g.recover(USE);
    g.advance(8_000_000);
    assert_eq!(everywhere(&g, "user:1:bio"), all("v2"));
    assert_eq!(g.divergent_keys(), 0);
}

/// Bug: a region that came back while it was cut off dropped its fenced
/// writes and never fetched what they had overwritten: a value that every
/// region once had stayed missing there after the cut healed.
#[test]
fn regression_fenced_region_recovers_behind_a_cut_and_is_never_repaired() {
    let mut g = Geo::new(Config::lesson(Strategy::Home));
    g.advance(1_000_000);
    g.assign_home("user:1", USE);
    g.call(put(US, "user:1:bio", "v1"));
    g.advance(1_000_000);
    g.partition(&[USE], &[AP, EU]);
    assert_eq!(g.call(put(US, "user:1:bio", "v2")).outcome, Outcome::Ok);
    g.crash(USE);
    g.advance(8_000_000);
    assert_eq!(g.stats().failovers[0].void_writes, 1);
    g.recover(USE);
    g.advance(8_000_000);
    assert!(!g.ready(USE), "it still holds the voided write");
    assert!(!g.router().in_rotation(USE));
    g.heal();
    g.advance(8_000_000);
    assert_eq!(everywhere(&g, "user:1:bio"), all("v1"));
    assert_eq!(g.divergent_keys(), 0);
    assert!(g.router().in_rotation(USE));
}

/// Bug: the region that forwarded a write died after the home had executed
/// it. The client retried through another region and the home executed the
/// same increment again: one request, one "ok", two points.
#[test]
fn regression_retry_after_the_forwarder_died_counts_twice() {
    // Also when the group's home moves between the two attempts: the new
    // home must know the request.
    for moved in [false, true] {
        let mut g = Geo::new(Config::lesson(Strategy::Home));
        g.advance(1_000_000);
        g.assign_home("user:1", AP);
        let id = g.submit(incr(US, "user:1:points"));
        while g.value(AP, "user:1:points").is_none() {
            g.advance(1_000);
        }
        g.crash(USE);
        if moved {
            let _ = g.start_move("user:1", EU);
            g.advance(500_000);
            assert_eq!(g.directory().group("user:1").home, EU);
        }
        g.advance(5_000_000);
        let done = g.take_completed();
        assert_eq!((done.len(), done[0].id), (1, id));
        assert_eq!((done[0].outcome, done[0].attempts), (Outcome::Ok, 2));
        assert_eq!(done[0].value.as_deref(), Some("1"));
        g.recover(USE);
        g.advance(5_000_000);
        assert_eq!(everywhere(&g, "user:1:points"), all("1"), "moved: {moved}");
    }
}

/// Bug: a failover moved only the groups that had an entry in the
/// directory. Users who had never moved kept their dead default home, so a
/// third of all users could not write until the region came back.
#[test]
fn regression_users_at_their_default_home_never_fail_over() {
    let mut g = Geo::new(Config::lesson(Strategy::Home));
    g.advance(1_000_000);
    let user = (0..)
        .map(|i| format!("user:{i}"))
        .find(|u| g.directory().group(u).home == USE)
        .unwrap();
    let key = format!("{user}:bio");
    g.call(put(US, &key, "v1"));
    g.advance(1_000_000);
    g.partition(&[USE], &[AP, EU]);
    g.call(put(US, &key, "never shipped"));
    g.crash(USE);
    g.heal();
    g.advance(10_000_000);
    assert_eq!(g.stats().failovers[0].void_writes, 1);
    let r = g.call(put(EUROPE, &key, "v2"));
    assert_eq!((r.outcome, r.executed_at), (Outcome::Ok, Some(EU)));
    g.recover(USE);
    g.advance(10_000_000);
    assert_eq!(everywhere(&g, &key), all("v2"));
}

/// Bug: a claim that timed out released its reservations with one message
/// each. If those were lost too, two regions kept the name for nobody, and
/// everybody else was told "contended" for ever.
#[test]
fn regression_lost_release_keeps_a_name_nobody_owns() {
    let mut g = Geo::new(Config::lesson(Strategy::Crdt));
    g.advance(1_000_000);
    let id = g.submit(claim(INDIA, "neo", "asha"));
    g.advance(30_000);
    // The reservations are on the wire; neither the votes nor the releases
    // will get through.
    g.partition(&[AP], &[EU, USE]);
    g.advance(3_000_000);
    let done = g.take_completed();
    assert_eq!((done[0].id, done[0].outcome), (id, Outcome::Timeout));
    g.heal();
    g.advance(20_000_000);
    let r = g.call(claim(US, "neo", "ben"));
    assert_eq!((r.outcome, r.value.as_deref()), (Outcome::Ok, Some("ben")));
}

/// Bug: a second claim by the same user took over the reservation of the
/// first. When the second one failed it released the name although the
/// first was committed, and while the winner's region was down another user
/// could claim the name as well: two owners.
#[test]
fn regression_second_claim_of_one_user_releases_the_first() {
    let mut g = Geo::new(Config::lesson(Strategy::Crdt));
    g.advance(1_000_000);
    // eu-west commits with ap-south's vote and dies before the record of
    // the new owner leaves it.
    g.partition(&[EU], &[USE]);
    let first = g.submit(claim(EUROPE, "neo", "asha").pinned(EU));
    while g.value(EU, "uname:neo").is_none() {
        g.advance(100);
    }
    g.crash(EU);
    // The same user tries again in ap-south, without a majority.
    g.partition(&[AP], &[USE]);
    let second = g.call(claim(INDIA, "neo", "asha").pinned(AP));
    assert_eq!(second.outcome, Outcome::Timeout);
    g.heal();
    g.advance(20_000_000);
    let other = g.call(claim(US, "neo", "ben").pinned(USE));
    assert_ne!(other.outcome, Outcome::Ok, "asha was told yes");
    g.recover(EU);
    g.advance(20_000_000);
    let done = g.take_completed();
    assert_eq!((done[0].id, done[0].outcome), (first, Outcome::Ok));
    assert_eq!(everywhere(&g, "uname:neo"), all("asha"));
}

/// Bug: reading a CRDT counter or set left the session token as it was, so
/// the next region could answer the same user with an older, smaller count.
#[test]
fn regression_counter_read_leaves_no_trace_in_the_token() {
    let mut g = Geo::new(Config::lesson(Strategy::Crdt));
    g.advance(1_000_000);
    for _ in 0..5 {
        g.call(incr(EUROPE, "likes"));
    }
    let get = |from| {
        Request::new(
            from,
            Op::Get {
                key: "likes".into(),
            },
        )
    };
    let a = g.call(get(EUROPE));
    assert_eq!(a.value.as_deref(), Some("5"));
    let b = g.call(get(INDIA).with_token(a.token));
    assert_eq!(b.value.as_deref(), Some("5"));
    // An increment shows the merged count, so it counts as a read, too.
    g.advance(1_000_000);
    g.call(incr(EUROPE, "likes"));
    g.advance(45_000);
    let c = g.call(incr(US, "likes"));
    assert_eq!(c.value.as_deref(), Some("7"), "it has eu-west's sixth");
    let d = g.call(get(INDIA).with_token(c.token));
    assert_eq!(d.value.as_deref(), Some("7"));
}

/// Bug: the readiness gate ignored every peer a region could not reach, so
/// a region that came back behind a cut was "ready" at once and served the
/// data it had when it crashed.
#[test]
fn regression_region_recovered_behind_a_cut_is_ready_at_once() {
    let mut g = Geo::new(Config::lesson(Strategy::Crdt));
    g.advance(1_000_000);
    g.crash(USE);
    g.advance(5_000_000);
    g.call(put(EUROPE, "k", "new"));
    g.partition(&[USE], &[AP, EU]);
    g.recover(USE);
    g.advance(10_000_000);
    assert!(!g.ready(USE) && !g.router().in_rotation(USE));
    g.heal();
    g.advance(10_000_000);
    assert!(g.ready(USE) && g.router().in_rotation(USE));
    // A partition alone takes no healthy region out of rotation.
    g.partition(&[USE], &[AP, EU]);
    g.advance(10_000_000);
    assert!(g.ready(USE) && g.router().in_rotation(USE));
}

/// Bug: a move to a region that is down or cut off began anyway and never
/// ended: every write of the group was refused although its home was fine.
#[test]
fn regression_move_to_a_dead_region_blocks_the_group() {
    let mut g = Geo::new(Config::lesson(Strategy::Home));
    g.advance(1_000_000);
    g.assign_home("user:1", EU);
    g.crash(USE);
    let _ = g.start_move("user:1", USE);
    g.advance(30_000_000);
    let r = g.call(put(EUROPE, "user:1:bio", "v"));
    assert_eq!((r.outcome, r.executed_at), (Outcome::Ok, Some(EU)));
    g.recover(USE);
    g.advance(10_000_000);
    // The new home dies while the move waits: the move is given up.
    g.call(put(EUROPE, "user:1:bio", "w"));
    let _ = g.start_move("user:1", USE);
    g.crash(USE);
    g.advance(30_000_000);
    let r = g.call(put(EUROPE, "user:1:bio", "x"));
    assert_eq!((r.outcome, r.executed_at), (Outcome::Ok, Some(EU)));
}

/// Bug: when the retry of a forwarded write ran out of regions, the client
/// was told "unavailable: nothing was done", although the home had executed
/// the first attempt.
#[test]
fn regression_unavailable_for_a_write_that_was_applied() {
    let mut g = Geo::new(Config::lesson(Strategy::Home));
    g.advance(1_000_000);
    g.assign_home("user:1", AP);
    g.submit(incr(US, "user:1:points"));
    while g.value(AP, "user:1:points").is_none() {
        g.advance(1_000);
    }
    for r in [AP, EU, USE] {
        g.crash(r);
    }
    g.advance(5_000_000);
    let done = g.take_completed();
    assert_eq!(done[0].outcome, Outcome::Timeout, "{:?}", done[0].detail);
    // A write that never left the client is still "nothing was done".
    let r = g.call(incr(US, "user:1:points"));
    assert_eq!(r.outcome, Outcome::Unavailable);
}
