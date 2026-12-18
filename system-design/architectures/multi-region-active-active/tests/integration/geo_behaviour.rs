//! Properties of the engine across many seeds: random writes from every
//! location under random partitions, crashes and loss.
//!
//! Author: Animesh Kumar Dubey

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
