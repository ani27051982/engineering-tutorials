//! Properties of the engine across many seeds: random writes from every
//! location under random partitions, crashes, loss and home moves.
//!
//! Author: Animesh Kumar Dubey

use multi_region_active_active::directory::group_of;
use multi_region_active_active::geo::{Config, Geo, Op, OpResult, Outcome, Request, Strategy};
use multi_region_active_active::rng::SplitMix64;
use multi_region_active_active::session::VersionVector;

const N: usize = 3;

fn incr(from: usize, key: &str) -> Request {
    Request::new(
        from,
        Op::Incr {
            key: key.into(),
            by: 1,
        },
    )
}

/// 4 s of random traffic with random faults, then everything healed,
/// recovered and given 10 s to settle.
fn chaos(cfg: Config, seed: u64) -> (Geo, Vec<OpResult>) {
    let mut rng = SplitMix64::new(seed);
    let mut g = Geo::new(cfg);
    g.advance(500_000);
    let mut done = Vec::new();
    let t0 = g.now_us();
    let mut down: Option<usize> = None;
    for step in 0..400u64 {
        g.run_until(t0 + step * 10_000);
        // A fault now and then.
        match rng.below(200) {
            0 => {
                let r = rng.below(3) as usize;
                let rest: Vec<usize> = (0..N).filter(|&x| x != r).collect();
                g.partition(&[r], &rest);
            }
            1 => g.heal(),
            2 if down.is_none() => {
                let r = rng.below(3) as usize;
                g.crash(r);
                down = Some(r);
            }
            3 => {
                if let Some(r) = down.take() {
                    g.recover(r);
                }
            }
            4 => {
                let a = rng.below(3) as usize;
                let b = (a + 1 + rng.below(2) as usize) % N;
                g.net_mut().set_loss(a, b, 0.2);
            }
            _ => {}
        }
        let from = rng.below(3) as usize;
        let k = rng.below(10);
        let req = match rng.below(4) {
            0 => incr(from, "likes#c"),
            1 => Request::new(
                from,
                Op::SetAdd {
                    key: "tags#s".into(),
                    elem: format!("t{k}"),
                },
            ),
            2 => Request::new(
                from,
                Op::SetRemove {
                    key: "tags#s".into(),
                    elem: format!("t{k}"),
                },
            ),
            _ => Request::new(
                from,
                Op::Put {
                    key: format!("k{k}"),
                    value: format!("{seed}-{step}"),
                },
            ),
        };
        g.submit(req);
        done.extend(g.take_completed());
    }
    g.heal();
    if let Some(r) = down {
        g.recover(r);
    }
    for a in 0..N {
        for b in 0..N {
            if a != b {
                g.net_mut().set_loss(a, b, 0.0);
            }
        }
    }
    g.advance(10_000_000);
    done.extend(g.take_completed());
    (g, done)
}

#[test]
fn every_strategy_converges_after_random_faults() {
    for seed in 0..12 {
        for s in [Strategy::Lww, Strategy::Crdt, Strategy::Home] {
            let mut cfg = Config::lesson(s);
            cfg.seed = seed;
            let (g, done) = chaos(cfg, seed);
            assert!(
                g.converged(),
                "{s:?} seed {seed}: {} keys differ",
                g.divergent_keys()
            );
            assert_eq!(done.len(), 400, "{s:?} seed {seed}: every request finished");
            assert_eq!(g.in_flight(), 0);
        }
    }
}

#[test]
fn crdt_counters_keep_every_acknowledged_increment() {
    for seed in 0..12 {
        let mut cfg = Config::lesson(Strategy::Crdt);
        cfg.seed = seed;
        let (g, done) = chaos(cfg, 100 + seed);
        let acked = done
            .iter()
            .filter(|r| r.kind == "incr" && r.outcome == Outcome::Ok)
            .count() as u64;
        let fin: u64 = g
            .value(0, "likes#c")
            .and_then(|v| v.parse().ok())
            .unwrap_or(0);
        assert_eq!(fin, acked, "seed {seed}");
    }
}

#[test]
fn links_that_reorder_still_converge() {
    let mut gaps = 0;
    for seed in 0..6 {
        let mut cfg = Config::lesson(Strategy::Crdt);
        cfg.seed = seed;
        // Ship every millisecond so jitter (1.5 ms mean) reorders batches.
        cfg.ship_interval_us = 1_000;
        let mut g = Geo::new(cfg);
        g.net_mut().fifo = false;
        g.advance(500_000);
        let t0 = g.now_us();
        let mut acked = 0;
        for i in 0..300u64 {
            g.run_until(t0 + i * 3_000);
            g.submit(incr((i % 3) as usize, "c"));
            acked += g
                .take_completed()
                .iter()
                .filter(|r| r.outcome == Outcome::Ok)
                .count();
        }
        g.advance(5_000_000);
        acked += g
            .take_completed()
            .iter()
            .filter(|r| r.outcome == Outcome::Ok)
            .count();
        assert!(g.converged(), "seed {seed}");
        assert_eq!(g.value(1, "c"), Some(acked.to_string()));
        gaps += g.stats().gap_entries;
    }
    assert!(gaps > 0, "reordering happened");
}

#[test]
fn a_session_never_reads_an_older_own_write() {
    for seed in 0..8 {
        let mut cfg = Config::lesson(Strategy::Crdt);
        cfg.seed = seed;
        let mut g = Geo::new(cfg);
        let mut rng = SplitMix64::new(seed);
        g.advance(500_000);
        let mut tok = VersionVector::new();
        let mut last: Option<u64> = None;
        for i in 0..150u64 {
            if rng.below(30) == 0 {
                let r = rng.below(3) as usize;
                let rest: Vec<usize> = (0..N).filter(|&x| x != r).collect();
                g.partition(&[r], &rest);
            }
            if rng.below(30) == 0 {
                g.heal();
            }
            let from = rng.below(3) as usize;
            if i % 2 == 0 {
                let r = g.call(
                    Request::new(
                        from,
                        Op::Put {
                            key: "user:1:n".into(),
                            value: i.to_string(),
                        },
                    )
                    .with_token(tok),
                );
                tok = r.token;
                if r.outcome == Outcome::Ok {
                    last = Some(i);
                }
            } else {
                let r = g.call(
                    Request::new(
                        from,
                        Op::Get {
                            key: "user:1:n".into(),
                        },
                    )
                    .with_token(tok),
                );
                if r.outcome == Outcome::Ok {
                    let v: u64 = r.value.as_deref().unwrap().parse().unwrap();
                    assert!(
                        Some(v) >= last,
                        "seed {seed} read {i}: got {v}, wrote {last:?}"
                    );
                    tok = r.token;
                }
            }
            g.advance(rng.below(50_000));
        }
    }
}

#[test]
fn stranded_writes_replay_when_the_region_returns() {
    let mut g = Geo::new(Config::lesson(Strategy::Crdt));
    g.advance(500_000);
    g.partition(&[2], &[0, 1]);
    for i in 0..50 {
        g.call(incr(2, &format!("c{}", i % 5)));
    }
    g.crash(2);
    g.heal();
    g.advance(2_000_000);
    assert_eq!(g.stranded(2).0, 50);
    assert_eq!(g.value(0, "c0"), None, "only us-east has them");
    g.recover(2);
    g.advance(3_000_000);
    for r in 0..N {
        assert_eq!(g.value(r, "c0").as_deref(), Some("10"));
    }
    assert!(g.converged());
    assert_eq!(g.stats().crashes[0].stranded, 50);
}

fn below(r: &mut SplitMix64, n: u64) -> usize {
    r.below(n) as usize
}

/// Crash, recover, cut, heal, lose messages: one random step. Never more
/// than two regions down.
fn random_fault(g: &mut Geo, r: &mut SplitMix64) {
    let x = below(r, N as u64);
    match r.below(14) {
        0 | 1 if g.is_up(x) && (0..N).filter(|&y| g.is_up(y)).count() > 1 => {
            g.crash(x);
        }
        2..=4 if !g.is_up(x) => g.recover(x),
        5 | 6 => g.partition(&[x], &[(x + 1) % N]),
        7 => g.partition(&[x], &[(x + 1) % N, (x + 2) % N]),
        8 | 9 => g.heal(),
        10 => {
            let p = [0.0, 0.2, 0.5][below(r, 3)];
            g.net_mut().set_loss(x, (x + 1) % N, p);
        }
        _ => {}
    }
}

/// End every fault and give the regions time to repair themselves.
fn end_all_faults(g: &mut Geo) {
    g.heal();
    for x in 0..N {
        g.net_mut().set_loss(x, (x + 1) % N, 0.0);
        if !g.is_up(x) {
            g.recover(x);
        }
    }
    g.advance(40_000_000);
    assert_eq!(g.divergent_keys(), 0);
    for x in 0..N {
        assert!(g.ready(x) && g.router().in_rotation(x), "region {x}");
    }
}

/// The promise of the home strategy, whatever happens in between: moves in
/// a row, forwarders that die, crashes, cuts, returns, failovers. Request
/// `i` on a key adds 2^i, so the final value says exactly which requests
/// were applied, and one applied twice would show as a wrong bit.
#[test]
fn home_regions_apply_every_acknowledged_increment_once_or_report_it_void() {
    let (mut acked, mut void, mut moves, mut failovers, mut replayed) = (0, 0, 0, 0, 0);
    for seed in 0..60u64 {
        let mut r = SplitMix64::new(seed ^ 0x686F_6D65);
        let mut cfg = Config::lesson(Strategy::Home);
        cfg.seed = seed;
        for s in cfg.skew_us.iter_mut() {
            *s = r.below(4_000_000) as i64 - 2_000_000;
        }
        let mut g = Geo::new(cfg);
        g.advance(1_000_000);
        let keys: Vec<String> = (0..4).map(|i| format!("user:{}:n", seed + i)).collect();
        let mut sent = [0u32; 4];
        let mut ops = std::collections::BTreeMap::new();
        let mut done = Vec::new();
        for _ in 0..120 {
            random_fault(&mut g, &mut r);
            let k = below(&mut r, 4);
            if r.below(4) == 0 {
                let _ = g.start_move(&group_of(&keys[k]), below(&mut r, 3));
            }
            if sent[k] < 62 {
                let op = Op::Incr {
                    key: keys[k].clone(),
                    by: 1 << sent[k],
                };
                ops.insert(g.submit(Request::new(below(&mut r, 3), op)), (k, sent[k]));
                sent[k] += 1;
            }
            // Often the forwarder dies while the request is on its way.
            g.advance(r.below(250_000));
            let x = below(&mut r, 3);
            if r.below(8) == 0 && (0..N).all(|y| g.is_up(y)) {
                g.crash(x);
            }
            let wait = [1_000, 300_000, 6_000_000][below(&mut r, 3)];
            g.advance(r.below(wait));
            done.extend(g.take_completed());
        }
        end_all_faults(&mut g);
        done.extend(g.take_completed());
        assert_eq!(done.len(), ops.len());
        assert!(g.directory().moving().is_empty(), "seed {seed}");
        let final_value = |k: usize| {
            g.value(0, &keys[k])
                .map_or(0, |v| v.parse::<i64>().unwrap())
        };
        for (k, n) in sent.iter().enumerate() {
            assert_eq!(
                final_value(k) >> n,
                0,
                "seed {seed}: something counted twice"
            );
        }
        let mut lost = 0;
        for a in &done {
            let (k, i) = ops[&a.id];
            let applied = final_value(k) >> i & 1 == 1;
            match (a.outcome, a.write) {
                (Outcome::Ok, Some((region, seq))) => {
                    let fenced = g.directory().is_fenced(&keys[k], region, seq);
                    assert_eq!(applied, !fenced, "seed {seed}: request {}", a.id);
                    acked += 1;
                    lost += u64::from(fenced);
                }
                (Outcome::Timeout, _) => {}
                (o, _) => assert!(!applied, "seed {seed}: {o:?} promises nothing was done"),
            }
        }
        let s = g.stats();
        let reported: u64 = s.failovers.iter().map(|f| f.void_writes).sum();
        assert!(
            lost <= reported,
            "seed {seed}: {lost} lost, {reported} reported"
        );
        void += lost;
        moves += s.moves.len();
        failovers += s.failovers.len();
        replayed += s.replayed;
    }
    // The search did reach the interesting cases.
    assert!(
        acked > 1_000 && void > 0 && moves > 50 && failovers > 50 && replayed > 0,
        "{acked} acked, {void} void, {moves} moves, {failovers} failovers, {replayed} replayed"
    );
}

/// A claimed name has one owner, and a name without an owner can be
/// claimed once the regions are back.
#[test]
fn a_claimed_name_has_one_owner_through_random_faults() {
    let mut owned = 0;
    for seed in 0..60u64 {
        let mut r = SplitMix64::new(seed ^ 0x6E61_6D65);
        let mut cfg = Config::lesson(Strategy::Crdt);
        cfg.seed = seed;
        let mut g = Geo::new(cfg);
        g.advance(1_000_000);
        let mut who = std::collections::BTreeMap::new();
        let mut done = Vec::new();
        for _ in 0..80 {
            random_fault(&mut g, &mut r);
            for _ in 0..r.below(4) {
                let user = format!("u{}", r.below(3));
                let op = Op::Claim {
                    name: format!("n{}", r.below(3)),
                    user: user.clone(),
                };
                who.insert(g.submit(Request::new(below(&mut r, 3), op)), user);
                g.advance(r.below(100_000));
            }
            let wait = [1_000, 300_000, 8_000_000][below(&mut r, 3)];
            g.advance(r.below(wait));
            done.extend(g.take_completed());
        }
        end_all_faults(&mut g);
        done.extend(g.take_completed());
        for n in 0..3 {
            let key = format!("uname:n{n}");
            let yes: std::collections::BTreeSet<&String> = done
                .iter()
                .filter(|a| a.key == key && a.outcome == Outcome::Ok)
                .map(|a| &who[&a.id])
                .collect();
            assert!(yes.len() <= 1, "seed {seed}: {key} promised to {yes:?}");
            let owner = g.value(0, &key);
            match yes.first() {
                Some(u) => {
                    owned += 1;
                    assert_eq!(owner.as_ref(), Some(*u), "seed {seed}");
                }
                None if owner.is_none() => {
                    let op = Op::Claim {
                        name: format!("n{n}"),
                        user: "late".into(),
                    };
                    assert_eq!(g.call(Request::new(1, op)).outcome, Outcome::Ok);
                }
                None => {}
            }
        }
        g.advance(10_000_000);
        for x in 0..N {
            assert_eq!(g.reservations(x), 0, "seed {seed}: region {x}");
        }
    }
    assert!(owned > 100, "{owned}");
}

/// The home remembers executed requests for a minute, but not a minute of
/// large values, and a retry of a large write still gets its whole answer.
#[test]
fn remembered_requests_do_not_hold_large_values() {
    let mut g = Geo::new(Config::lesson(Strategy::Home));
    g.advance(1_000_000);
    g.assign_home("user:1", 0);
    let big = "x".repeat(60_000);
    let put = || Op::Put {
        key: "user:1:bio".into(),
        value: big.clone(),
    };
    for _ in 0..50 {
        assert_eq!(g.call(Request::new(0, put())).outcome, Outcome::Ok);
    }
    g.advance(1_000_000);
    for r in 0..N {
        assert!(g.replay_bytes(r) < 60_000, "{}", g.replay_bytes(r));
    }
    // The us forwards one more write and dies before the answer is back.
    let done = g.log_end(0);
    let id = g.submit(Request::new(2, put()));
    while g.log_end(0) == done {
        g.advance(1_000);
    }
    g.crash(2);
    g.advance(5_000_000);
    let a = g.take_completed().pop().expect("answered");
    assert_eq!((a.id, a.outcome, a.attempts), (id, Outcome::Ok, 2));
    assert_eq!(a.value.as_deref(), Some(big.as_str()));
    assert_eq!((g.stats().replayed, g.log_end(0)), (1, done + 1));
}

/// After a cut the sender finds out at its next retransmit timer that
/// nothing arrived: catching up takes at most that timeout (1 s) plus about
/// a round trip, and how much of it depends on when the link heals.
#[test]
fn catch_up_after_a_heal_waits_for_the_retransmit_timer() {
    let mut times = Vec::new();
    for heal_ms in (0..1_000).step_by(50) {
        let mut g = Geo::new(Config::lesson(Strategy::Crdt));
        g.advance(1_000_000);
        g.partition(&[2], &[0, 1]);
        g.advance(100_000);
        g.call(Request::new(
            2,
            Op::Put {
                key: "k".into(),
                value: "v".into(),
            },
        ));
        g.advance(5_000_000 + heal_ms * 1_000);
        g.heal();
        let healed = g.now_us();
        while g.backlog(2, 0) + g.backlog(2, 1) > 0 {
            g.advance(1_000);
        }
        times.push((g.now_us() - healed) / 1_000);
    }
    let (min, max) = (*times.iter().min().unwrap(), *times.iter().max().unwrap());
    assert!(min < 200, "{times:?}");
    assert!((900..1_150).contains(&max), "{times:?}");
}
