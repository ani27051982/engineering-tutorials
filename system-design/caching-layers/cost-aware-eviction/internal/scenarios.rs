//! The deterministic scripts behind the golden files: the lesson's worked
//! examples, the failure test and the comparison tables.
//!
//! `cmd/golden` (`make golden`) writes their output to
//! `tests/regression/golden/`, `cmd/scenarios` prints it, and the regression
//! suite runs them again and compares. All three include this one file, so
//! they cannot drift apart.
//!
//! Author: Animesh Kumar Dubey

use cost_aware_eviction::flash::{Admission, FlashConfig};
use cost_aware_eviction::gdsf::{Aging, CostModel, Gdsf};
use cost_aware_eviction::policy::{EvictionPolicy, Item, PolicyKind, Touch};
use cost_aware_eviction::recovery::{
    measure, Incident, Recovery, AFTER, FLASH_DOWN, SCAN_ROWS, SEED as RECOVERY_SEED, WARMUP,
    WINDOW,
};
use cost_aware_eviction::rng::{pct, round_to};
use cost_aware_eviction::s3fifo::S3Fifo;
use cost_aware_eviction::sieve::Sieve;
use cost_aware_eviction::sim::{
    compare, replay, Report, Sim, Source, FLASH_TIMES_MEMORY, SEED, TRACE_READS,
};
use cost_aware_eviction::trace::{Workload, COLD_BASE};
use serde_json::{json, Value};

/// Every golden file: (name without .json, content).
pub fn all() -> Vec<(&'static str, Value)> {
    vec![
        ("step_by_step", step_by_step()),
        ("one_hit_items", one_hit_items()),
        ("value_of_a_hit", value_of_a_hit()),
        ("size_and_inflation", size_and_inflation()),
        ("flash_tier", flash_tier()),
        ("failure", failure()),
        ("loadtest", loadtest()),
    ]
}

fn letter(key: u64) -> String {
    char::from(b'A' + key as u8).to_string()
}

/// Example 1: twelve reads through LRU, SIEVE and S3-FIFO caches of five
/// items, with every queue after every step. Counters follow the letter.
pub fn step_by_step() -> Value {
    let reads = "ABCAABDEFGBA";
    let policies: [Box<dyn EvictionPolicy>; 3] = [
        PolicyKind::Lru.build(5, 5),
        Box::new(Sieve::new(5)),
        Box::new(S3Fifo::new(5)),
    ];
    let tables = policies.map(|mut p| {
        let mut hits = 0;
        let steps: Vec<Value> = reads
            .bytes()
            .map(|b| {
                let key = u64::from(b - b'A');
                let touch = p.touch(key);
                let gone = match touch {
                    Touch::Miss => p.insert(Item::new(key, 1, 1)),
                    _ => Vec::new(),
                };
                p.hit(key);
                hits += u32::from(touch != Touch::Miss);
                let counters = p.name() != "lru";
                let queues: serde_json::Map<String, Value> = p
                    .queues()
                    .into_iter()
                    .map(|q| {
                        let show = |&(k, n): &(u64, u8)| match counters && q.name != "ghost" {
                            true => format!("{}{n}", letter(k)),
                            false => letter(k),
                        };
                        let items: Vec<String> = q.items.iter().map(show).collect();
                        (q.name.to_string(), json!(items.join(" ")))
                    })
                    .collect();
                json!({
                    "read": letter(key),
                    "hit": touch != Touch::Miss,
                    "evicted": gone.iter().map(|i| letter(i.key)).collect::<String>(),
                    "queues": queues,
                    "hand": p.hand().map(letter),
                })
            })
            .collect();
        json!({"policy": p.name(), "hits": hits, "steps": steps})
    });
    json!({"reads": reads, "capacity_items": 5, "newest_first": true, "policies": tables})
}

/// Example 2: how much of the cache items read only once occupy, and for
/// how long, when half of the reads ask for such items.
pub fn one_hit_items() -> Value {
    let workload = Workload::OneHit;
    let trace = workload.trace(TRACE_READS, SEED);
    let capacity = workload.catalogue_bytes() / 10;
    let slots = capacity / workload.item(1).size;
    let one_offs = trace.iter().filter(|i| i.key > COLD_BASE).count();
    let best = {
        // An endless cache still misses the first read of every item.
        let mut seen = std::collections::HashSet::new();
        trace.iter().filter(|i| !seen.insert(i.key)).count()
    };
    let rows: Vec<Value> = PolicyKind::ALL
        .into_iter()
        .map(|kind| {
            let mut sim = Sim::new(kind.build(capacity, slots as usize), None);
            let (mut held, mut samples) = (0, 0);
            for (i, &item) in trace.iter().enumerate() {
                sim.read(item);
                // Look every 1,000 reads once the cache is full.
                if i >= 20_000 && i % 1_000 == 0 {
                    let queues = sim.cache().policy().queues();
                    let live = queues.iter().filter(|q| q.name != "ghost");
                    let keys = live.flat_map(|q| q.items.iter().map(|&(k, _)| k));
                    held += keys.filter(|&k| k > COLD_BASE).count();
                    samples += 1;
                }
            }
            let occupied = held as f64 / f64::from(samples);
            json!({
                "policy": kind.as_str(),
                "hit_pct": sim.report().hit_pct(),
                "cache_held_by_one_offs_pct": round_to(100.0 * occupied / slots as f64, 1),
                // Little's law: mean number held = arrivals per read x mean stay.
                "mean_stay_reads": round_to(occupied / 0.5, 0) as u64,
            })
        })
        .collect();
    json!({
        "reads": trace.len(),
        "one_off_reads_pct": pct(one_offs as u64, trace.len() as u64),
        "cache_items": slots,
        "best_possible_hit_pct": pct((trace.len() - best) as u64, trace.len() as u64),
        "policies": rows,
    })
}

fn row(r: &Report) -> Value {
    json!({
        "policy": r.policy,
        "hit_pct": r.hit_pct(),
        "byte_hit_pct": r.byte_hit_pct(),
        "db_time_saved_pct": r.db_saved_pct(),
        "db_minutes_spent": round_to(r.cost_spent_us as f64 / 60e6, 1),
    })
}

/// Example 3: the same hit ratio, a very different database bill.
pub fn value_of_a_hit() -> Value {
    // By hand: 10 reads each of a 2 ms and a 2 s item, room for one of them.
    let (cheap, dear) = (2_000u64, 2_000_000u64);
    let by_hand = [
        ("keeps the cheap item", cheap),
        ("keeps the slow item", dear),
    ]
    .map(|(name, kept)| {
        let total = 10 * (cheap + dear);
        json!({
            "cache": name,
            "hits": 9, "reads": 20,
            "hit_pct": pct(9, 20),
            "db_ms_spent": (total - 9 * kept) / 1_000,
            "db_time_saved_pct": pct(9 * kept, total),
        })
    });
    let trace = Workload::Mixed.trace(TRACE_READS, SEED);
    let capacity = Workload::Mixed.catalogue_bytes() / 10;
    let rows: Vec<Value> = PolicyKind::ALL
        .into_iter()
        .map(|k| row(&replay(k, capacity, None, &trace)))
        .collect();
    let total: u64 = trace.iter().map(|i| i.cost_us).sum();
    json!({
        "by_hand": by_hand,
        "reads": trace.len(),
        "memory_mb": capacity / 1_000_000,
        "db_minutes_without_cache": round_to(total as f64 / 60e6, 1),
        "policies": rows,
    })
}

/// Example 4: sizes, cost models and the inflation value.
pub fn size_and_inflation() -> Value {
    json!({
        "one_large_or_ten_small": large_or_small(),
        "what_to_optimise": cost_models(),
        "stale_favourites": stale_favourites(),
        "frozen_clock": frozen_clock(),
    })
}

/// Room for 100 KB; one item of 90 KB and ten of 10 KB, read in turn.
fn large_or_small() -> Value {
    let kb = 1_000;
    let mut round = vec![Item::new(0, 90 * kb, 1)];
    round.extend((1..=10).map(|k| Item::new(k, 10 * kb, 1)));
    let policies: [Box<dyn EvictionPolicy>; 3] = [
        PolicyKind::Lru.build(100 * kb, 5),
        PolicyKind::Sieve.build(100 * kb, 5),
        Box::new(Gdsf::new(100 * kb, CostModel::Uniform, Aging::Full)),
    ];
    let rows = policies.map(|p| {
        let mut sim = Sim::new(p, None);
        for _ in 0..100 {
            sim.run(&round);
        }
        let held = sim.cache().policy().queues()[0].items.len();
        let r = sim.report();
        json!({
            "policy": r.policy, "hit_pct": r.hit_pct(), "byte_hit_pct": r.byte_hit_pct(),
            "items_held_at_the_end": held,
        })
    });
    json!({"capacity_kb": 100, "large_kb": 90, "small": "10 x 10 KB", "rounds": 100,
           "policies": rows})
}

/// GDSF with three meanings of "cost", next to the policies that ignore it.
fn cost_models() -> Value {
    let trace = Workload::Mixed.trace(TRACE_READS, SEED);
    let capacity = Workload::Mixed.catalogue_bytes() / 10;
    let mut rows: Vec<Value> = [PolicyKind::Lru, PolicyKind::Sieve, PolicyKind::S3Fifo]
        .into_iter()
        .map(|k| row(&replay(k, capacity, None, &trace)))
        .collect();
    for (name, cost) in [
        ("gdsf, cost = 1", CostModel::Uniform),
        ("gdsf, cost = packets", CostModel::Packets),
        ("gdsf, cost = database time", CostModel::DbTime),
    ] {
        let gdsf = Gdsf::new(capacity, cost, Aging::Full);
        let mut r = row(&Sim::new(Box::new(gdsf), None).run(&trace).report());
        r["policy"] = json!(name);
        rows.push(r);
    }
    json!(rows)
}

/// The popular set changes every 40,000 reads. Without L the counts of the
/// first set win for ever.
fn stale_favourites() -> Value {
    let trace = Workload::Shift.trace(TRACE_READS, SEED);
    let capacity = Workload::Shift.catalogue_bytes() / 10;
    let rows = [("with L", Aging::Full), ("without L", Aging::Off)].map(|(name, aging)| {
        let mut sim = Sim::new(
            Box::new(Gdsf::new(capacity, CostModel::DbTime, aging)),
            None,
        );
        let hits: Vec<f64> = trace
            .chunks(trace.len() / 5)
            .map(|phase| {
                let hits = phase.iter().filter(|&&i| sim.read(i) != Source::Database);
                pct(hits.count() as u64, phase.len() as u64)
            })
            .collect();
        json!({"gdsf": name, "hit_pct_per_phase": hits})
    });
    json!({"reads_per_phase": trace.len() / 5, "runs": rows})
}

/// Two items read three times each fill the cache; then C is read ten times.
fn frozen_clock() -> Value {
    let rows = [
        ("evictions and refusals", Aging::Full),
        ("evictions only", Aging::EvictionsOnly),
        ("never", Aging::Off),
    ]
    .map(|(name, aging)| {
        let mut g = Gdsf::new(2, CostModel::Uniform, aging);
        let mut hits = 0;
        let mut first_hit = None;
        for (i, key) in [0, 1, 0, 1, 0, 1].into_iter().chain([2; 10]).enumerate() {
            if g.touch(key) == Touch::Miss {
                g.insert(Item::new(key, 1, 1));
            } else {
                g.hit(key);
                hits += u32::from(key == 2);
                if key == 2 {
                    first_hit = first_hit.or(Some(i - 5));
                }
            }
        }
        json!({"clock_rises_on": name, "hits_on_c": hits, "first_hit_on_read": first_hit,
               "clock_at_the_end": g.inflation()})
    });
    // At scale: some cached item is nearly always lower than a newcomer, so
    // the clock keeps moving either way.
    let trace = Workload::Mixed.trace(TRACE_READS, SEED);
    let capacity = Workload::Mixed.catalogue_bytes() / 100;
    let at_scale = [Aging::Full, Aging::EvictionsOnly].map(|aging| {
        let gdsf = Gdsf::new(capacity, CostModel::DbTime, aging);
        row(&Sim::new(Box::new(gdsf), None).run(&trace).report())
    });
    json!({"reads": "A B A B A B, then C ten times", "capacity_items": 2, "runs": rows,
           "mixed_trace_1pct_memory": {"evictions and refusals": at_scale[0],
                                       "evictions only": at_scale[1]}})
}

/// Example 5: what each admission rule writes to flash and what it is worth.
pub fn flash_tier() -> Value {
    let trace = Workload::Mixed.trace(TRACE_READS, SEED);
    let memory = Workload::Mixed.catalogue_bytes() / 100;
    let flash = 10 * memory;
    let budget = 3 * flash;
    let kinds = [PolicyKind::Lru, PolicyKind::S3Fifo, PolicyKind::Gdsf];
    let rules = [
        (None, None),
        (Some(Admission::All), None),
        (Some(Admission::Random(20)), None),
        (Some(Admission::RejectFirst), None),
        (Some(Admission::Reread), None),
        (Some(Admission::All), Some(budget)),
        (Some(Admission::RejectFirst), Some(budget)),
    ];
    let mut rows = Vec::new();
    for kind in kinds {
        for (rule, budget_per_day) in rules {
            let cfg = rule.map(|admission| FlashConfig {
                capacity: flash,
                admission,
                budget_per_day,
                remember: 5_000,
            });
            let r = replay(kind, memory, cfg, &trace);
            rows.push(json!({
                "policy": r.policy,
                "rule": rule.map_or("no flash".into(), Admission::label),
                "budget": budget_per_day.is_some(),
                "memory_hit_pct": pct(r.tier.memory_hits, r.reads),
                "flash_hit_pct": pct(r.tier.flash_hits, r.reads),
                "hit_pct": r.hit_pct(),
                "byte_hit_pct": r.byte_hit_pct(),
                "db_time_saved_pct": r.db_saved_pct(),
                "written_mb": r.flash_written / 1_000_000,
                "drive_writes_per_day": r.drive_writes_per_day(),
                "refused_by_budget": r.flash_over_budget,
            }));
        }
    }
    json!({
        "flash": "simulated",
        "memory_mb": round_to(memory as f64 / 1e6, 1),
        "flash_mb": round_to(flash as f64 / 1e6, 1),
        "budget_mb_per_day": round_to(budget as f64 / 1e6, 1),
        "reads": trace.len(),
        "days": round_to(trace.len() as f64 / 86_400.0, 2),
        "runs": rows,
    })
}

/// How many items are newer than SIEVE's hand when the scans start: the ones
/// a scan can still push out. Everything older is behind the hand.
fn items_ahead_of_the_hand(capacity: u64) -> usize {
    let mut sim = Sim::new(Box::new(Sieve::new(capacity)), None);
    sim.run(&Workload::Zipf.trace(WARMUP + AFTER, RECOVERY_SEED)[..WARMUP]);
    let sieve = sim.cache().policy();
    let queue = &sieve.queues()[0].items;
    let ahead = queue.iter().take_while(|&&(k, _)| Some(k) != sieve.hand());
    ahead.count()
}

/// How many of the 2,000 items that were popular in the first phase are
/// still in memory after popularity has moved on.
fn leftovers_after_a_shift() -> Value {
    let trace = Workload::Shift.trace(TRACE_READS, SEED);
    let phase = TRACE_READS / 5;
    let capacity = Workload::Shift.catalogue_bytes() / 10;
    let rows = PolicyKind::ALL.map(|kind| {
        let mut sim = Sim::new(kind.build(capacity, 2_000), None);
        sim.run(&trace[..phase]);
        let left: Vec<usize> = trace[phase..2 * phase]
            .chunks(phase / 4)
            .map(|reads| {
                let queues = sim.run(reads).cache().policy().queues();
                let live = queues.iter().filter(|q| q.name != "ghost");
                let keys = live.flat_map(|q| q.items.iter().map(|&(k, _)| k));
                keys.filter(|&k| k <= 2_000).count()
            })
            .collect();
        json!({"policy": kind.as_str(), "old_favourites_in_memory": left})
    });
    json!({"cache_items": 2_000, "every_reads": phase / 4, "policies": rows})
}

fn recovery(r: &Recovery) -> Value {
    json!({
        "policy": r.policy,
        "before_pct": r.before_pct,
        "worst_drop_pts": r.worst_drop_pts,
        "reads_to_recover": r.reads_to_recover,
        "extra_db_reads": r.extra_db_reads,
        "hit_pct_per_1000_reads": r.windows_pct[WARMUP / WINDOW - 5..],
    })
}

/// The failure test: three kinds of scan and the loss of the flash tier.
pub fn failure() -> Value {
    let capacity = Workload::Zipf.catalogue_bytes() / 10;
    let per_policy = |capacity, flash: Option<FlashConfig>, incident| {
        let rows = PolicyKind::ALL.map(|k| recovery(&measure(k, capacity, flash, incident)));
        json!(rows)
    };
    let scan = |i: Incident| json!({"scan": i.as_str(), "policies": per_policy(capacity, None, i)});
    let memory = Workload::Zipf.catalogue_bytes() / 20;
    let loss = |admission: Admission| {
        let flash = FlashConfig {
            capacity: FLASH_TIMES_MEMORY * memory,
            admission,
            budget_per_day: None,
            remember: 20_000,
        };
        json!({"rule": admission.label(),
               "policies": per_policy(memory, Some(flash), Incident::FlashLoss)})
    };
    let scans = [
        Incident::ScanAlone,
        Incident::ScanMixed,
        Incident::ScanTwice,
    ]
    .map(scan);
    let losses = [Admission::All, Admission::RejectFirst, Admission::Reread].map(loss);
    json!({
        "user_reads_before": WARMUP,
        "user_reads_after": AFTER,
        "window": WINDOW,
        "scans": {
            "cache_items": capacity / Workload::Zipf.item(1).size,
            "rows": SCAN_ROWS,
            "items_newer_than_the_sieve_hand": items_ahead_of_the_hand(capacity),
            "runs": scans,
        },
        "popularity_shift": leftovers_after_a_shift(),
        "flash_loss": {
            "memory_items": memory / Workload::Zipf.item(1).size,
            "flash_items": FLASH_TIMES_MEMORY * memory / Workload::Zipf.item(1).size,
            "down_for_reads": FLASH_DOWN,
            "runs": losses,
        },
    })
}

/// The comparison behind `make load-test`: every policy on every workload.
pub fn loadtest() -> Value {
    let cells: Vec<Value> = compare()
        .iter()
        .map(|c| {
            let (m, f) = (&c.memory, &c.with_flash);
            json!({
                "workload": c.workload.as_str(),
                "memory_pct_of_catalogue": c.memory_share,
                "policy": m.policy,
                "hit_pct": m.hit_pct(),
                "byte_hit_pct": m.byte_hit_pct(),
                "db_time_saved_pct": m.db_saved_pct(),
                "exclusive_locks_per_100_hits": m.locks_per_100_hits(),
                "counter_writes_per_100_hits": m.counter_writes_per_100_hits(),
                "search_steps_per_100_evictions": m.steps_per_100_evictions(),
                "with_flash_hit_pct": f.hit_pct(),
                "with_flash_db_time_saved_pct": f.db_saved_pct(),
                "flash_written_mb": f.flash_written / 1_000_000,
            })
        })
        .collect();
    json!({
        "reads_per_trace": TRACE_READS,
        "seed": SEED,
        "flash": format!("simulated, {FLASH_TIMES_MEMORY} x memory, admits everything"),
        "cells": cells,
    })
}
