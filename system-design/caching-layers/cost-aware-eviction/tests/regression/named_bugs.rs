//! One test per bug that is easy to reintroduce. The name says which.
//!
//! Author: Animesh Kumar Dubey

use cost_aware_eviction::flash::{Admission, Flash, FlashConfig, Offer};
use cost_aware_eviction::gdsf::{Aging, CostModel, Gdsf};
use cost_aware_eviction::http::{read_request, Response};
use cost_aware_eviction::metrics::read_metric;
use cost_aware_eviction::policy::{EvictionPolicy, Item, PolicyKind, Touch};
use cost_aware_eviction::s3fifo::S3Fifo;
use cost_aware_eviction::server::{CacheService, ServiceConfig, MAX_ADVANCE_US, MAX_COST_US};
use cost_aware_eviction::sieve::Sieve;
use cost_aware_eviction::sim::{replay, Source, SEED, TRACE_READS};
use cost_aware_eviction::tier::{Lookup, TieredCache};
use cost_aware_eviction::trace::{mixed_size, Workload, CATALOGUE};

fn one(key: u64) -> Item {
    Item::new(key, 1, 1)
}

fn keys(p: &dyn EvictionPolicy, queue: usize) -> Vec<u64> {
    let q = &p.queues()[queue];
    q.items.iter().map(|&(k, _)| k).collect()
}

fn flash_cfg(admission: Admission) -> FlashConfig {
    FlashConfig {
        capacity: 1_000,
        admission,
        budget_per_day: None,
        remember: 100,
    }
}

/// Moving survivors to the head turns SIEVE into CLOCK: old popular items
/// mix with new ones and the hand has to pass them again and again.
#[test]
fn regression_sieve_moves_survivors_to_the_head() {
    let mut c = Sieve::new(3);
    (1..=3).for_each(|k| drop(c.insert(one(k))));
    c.touch(1);
    assert_eq!(c.insert(one(4)), [one(2)]);
    assert_eq!(keys(&c, 0), [4, 3, 1], "1 keeps its place at the tail");
}

/// The hand is an index. If the item under it is removed and the slot is
/// reused by a new item, the hand jumps to the head and skips the queue.
#[test]
fn regression_sieve_hand_stays_on_a_removed_item() {
    let mut c = Sieve::new(4);
    (1..=4).for_each(|k| drop(c.insert(one(k))));
    c.insert(one(5)); // evicts 1, the hand rests on 2
    assert_eq!(c.hand(), Some(2));
    assert!(c.remove(2));
    assert_eq!(c.hand(), Some(3), "the hand moves to the newer neighbour");
    c.insert(one(6)); // takes the free slot of 2
    assert_eq!(c.insert(one(7)), [one(3)]);
}

/// With `freq >= 1` as the test, one re-read is enough for main, and a scan
/// that reads each row twice fills it.
#[test]
fn regression_s3fifo_promotes_after_a_single_reread() {
    let mut c = S3Fifo::new(2);
    c.insert(one(1));
    c.insert(one(2));
    c.touch(1);
    assert_eq!(c.insert(one(3)), [one(1)]);
    assert!(keys(&c, 1).is_empty());
}

/// Keeping the counter on the way to main gives an item up to three free
/// rounds there for reads that main never saw.
#[test]
fn regression_s3fifo_keeps_the_counter_on_the_way_to_main() {
    let mut c = S3Fifo::new(2);
    c.insert(one(1));
    c.insert(one(2));
    for _ in 0..3 {
        c.touch(1);
    }
    c.insert(one(3));
    assert_eq!(c.queues()[1].items, [(1, 0)]);
}

/// "Small is under 10%, so evict from main" never ends when main is empty
/// and the new item needs more than what is free.
#[test]
fn regression_s3fifo_loops_forever_when_main_is_empty() {
    let mut c = S3Fifo::new(100);
    let small = Item::new(1, 5, 1);
    c.insert(small);
    assert_eq!(c.insert(Item::new(2, 96, 1)), [small]);
    assert_eq!((c.len(), c.used()), (1, 96));
}

/// Looking in the ghost queue after making room can miss the key: making
/// room adds a ghost, which may push this very key out.
#[test]
fn regression_s3fifo_checks_the_ghost_queue_after_evicting() {
    let mut c = S3Fifo::new(2); // main, and so ghost, holds 2 items
    (1..=4).for_each(|k| drop(c.insert(one(k))));
    assert_eq!(keys(&c, 2), [2, 1], "1 is the oldest ghost");
    c.insert(one(1)); // evicts 3, whose ghost would replace 1
    assert_eq!(keys(&c, 1), [1], "1 was remembered");
}

/// Without L the items that were popular once are never replaced.
#[test]
fn regression_gdsf_without_inflation_keeps_stale_favourites() {
    let survivors = |aging| {
        let mut c = Gdsf::new(10, CostModel::DbTime, aging);
        for k in 0..10 {
            c.insert(one(k));
            (0..20).for_each(|_| c.hit(k));
        }
        // A new set of ten items, each read 50 times, in turn.
        for _ in 0..50 {
            for k in 100..110 {
                match c.touch(k) {
                    Touch::Miss => drop(c.insert(one(k))),
                    _ => c.hit(k),
                }
            }
        }
        keys(&c, 0).into_iter().filter(|&k| k < 100).count()
    };
    assert_eq!(survivors(Aging::Full), 0);
    assert_eq!(survivors(Aging::Off), 10);
}

/// If only evictions raise L, a full cache of items read more than once
/// refuses every newcomer, so nothing is evicted, so L never rises.
#[test]
fn regression_gdsf_refusals_leave_the_clock_frozen() {
    let reads_until_cached = |aging| {
        let mut c = Gdsf::new(1, CostModel::Uniform, aging);
        c.insert(one(1));
        (0..5).for_each(|_| c.hit(1));
        (1..=100).find(|_| c.insert(one(2)).first() != Some(&one(2)))
    };
    assert_eq!(reads_until_cached(Aging::Full), Some(6));
    assert_eq!(reads_until_cached(Aging::EvictionsOnly), None);
}

/// Evicting one victim at a time and refusing the newcomer at the next one
/// loses the first victim for nothing.
#[test]
fn regression_gdsf_evicts_for_an_item_it_then_refuses() {
    let mut c = Gdsf::new(20, CostModel::DbTime, Aging::Full);
    c.insert(Item::new(1, 10, 10));
    c.insert(Item::new(2, 10, 1_000));
    let big = Item::new(3, 20, 100); // outranks 1 but not 2, needs both
    assert_eq!(c.insert(big), [big]);
    assert_eq!(c.len(), 2);
}

/// Two readers miss on the same key and both store it.
#[test]
fn regression_second_fill_of_a_key_is_counted_twice() {
    for kind in PolicyKind::ALL {
        let mut c: TieredCache<u8> = TieredCache::new(kind.build(100, 10), None);
        c.fill(Item::new(1, 40, 1), 1, 0);
        c.fill(Item::new(1, 40, 1), 1, 0);
        assert_eq!((c.policy().used(), c.policy().len()), (40, 1));
        c.invalidate(1);
        assert_eq!(c.policy().used(), 0, "{}", kind.as_str());
    }
}

/// An item that comes back from flash also stays there. A write that only
/// drops it from memory leaves the old value to be found later.
#[test]
fn regression_write_leaves_the_old_value_in_flash() {
    let flash = Some(flash_cfg(Admission::All));
    let mut c = TieredCache::new(PolicyKind::Lru.build(1, 1), flash);
    c.fill(one(1), "old", 0);
    c.fill(one(2), "x", 0);
    assert_eq!(c.flash_get(1, 0), Some("old"));
    assert_eq!(c.holds(1), (true, true));
    c.invalidate(1);
    assert_eq!((c.lookup(1), c.flash_get(1, 0)), (Lookup::Miss, None));
}

/// An item that alternates between the tiers must not be written each time.
#[test]
fn regression_item_back_from_flash_is_written_again() {
    let flash = Some(flash_cfg(Admission::All));
    let mut c = TieredCache::new(PolicyKind::Lru.build(1, 1), flash);
    c.fill(one(1), (), 0);
    c.fill(one(2), (), 0);
    for _ in 0..50 {
        assert_eq!(c.flash_get(1, 0), Some(()));
        assert_eq!(c.flash_get(2, 0), Some(()));
    }
    assert_eq!(c.flash().unwrap().written_bytes(), 2);
}

/// Taking from the write budget before asking the rule lets refused items
/// use it up.
#[test]
fn regression_refused_items_spend_the_write_budget() {
    let mut f = Flash::new(FlashConfig {
        budget_per_day: Some(24 * 100), // 100 bytes in the first hour
        ..flash_cfg(Admission::Reread)
    });
    for k in 0..100 {
        assert_eq!(f.offer(Item::new(k, 50, 1), (), false, 0), Offer::Refused);
    }
    assert_eq!(f.offer(Item::new(200, 50, 1), (), true, 0), Offer::Written);
}

/// A reader fetched version 1, a writer stored version 2 and dropped the
/// key, then the reader stores version 1. There is no TTL to end it.
#[test]
fn regression_slow_fill_after_a_write_stores_the_old_value() {
    let s = CacheService::new(&ServiceConfig::default());
    let old = s.db().read(5).expect("item 5");
    s.write(5, "new".into(), None).expect("item 5");
    s.store(5, &old);
    let (row, source) = s.read(5).expect("item 5");
    assert_eq!((row.value.as_str(), source), ("new", Source::Database));
    let page = s.render_metrics();
    assert!(page.contains("cae_stale_fills_refused_total 1\n"));
}

/// Padding a value with a format width panics above 65,535 bytes.
#[test]
fn regression_rows_over_64_kb_panic() {
    let s = CacheService::new(&ServiceConfig::default());
    let big = (1..=CATALOGUE).find(|&k| mixed_size(k) > 65_535).unwrap();
    let (row, _) = s.read(big).expect("a large item");
    assert_eq!(row.value.len() as u64, mixed_size(big));
}

fn ask(s: &CacheService, method: &str, target: &str, body: &str) -> Response {
    let length = body.len();
    let raw = format!("{method} {target} HTTP/1.1\r\ncontent-length: {length}\r\n\r\n{body}");
    s.handle(&read_request(raw.as_bytes()).expect("a request"))
}

/// The share of reads that an endless cache answers was once reported as the
/// share that it misses.
#[test]
fn regression_an_endless_cache_reports_its_misses_as_hits() {
    let g = crate::golden_files::golden("one_hit_items");
    let best = crate::golden_files::num(&g["best_possible_hit_pct"]);
    let trace = Workload::OneHit.trace(TRACE_READS, SEED);
    // Room for everything: nothing is ever evicted.
    let endless = replay(PolicyKind::Lru, u64::MAX / 2, None, &trace);
    assert_eq!((endless.tier.evictions, endless.hit_pct()), (0, best));
    let one_offs = crate::golden_files::num(&g["one_off_reads_pct"]);
    assert!(best < 100.0 - one_offs, "a one-off read is never a hit");
}

/// A rebuild time near 2^64 us pins its item in GDSF, and two reads of it
/// overflow the sums of database time (a panic in a debug build).
#[test]
fn regression_an_absurd_cost_overflows_the_database_time() {
    let s = CacheService::new(&ServiceConfig::default());
    for id in 1..=3 {
        ask(&s, "PUT", &format!("/items/{id}?cost_us={}", u64::MAX), "x");
        (0..3).for_each(|_| drop(s.read(id).expect("an item")));
    }
    let page = s.render_metrics();
    let seconds = |result: &str| read_metric(&page, "cae_db_seconds_total", result);
    let most = MAX_COST_US as f64 / 1e6;
    let (spent, saved) = (seconds("spent"), seconds("saved"));
    assert!(spent > 0.0 && spent <= 3.0 * most, "{spent} s spent");
    assert!(saved > 0.0 && saved <= 6.0 * most, "{saved} s saved");
}

/// One call was limited, the sum of all calls was not: the clock wrapped,
/// went back, and the write budget earned nothing any more.
#[test]
fn regression_many_clock_advances_overflow_the_clock() {
    let s = CacheService::new(&ServiceConfig::default());
    let most = format!("/admin/clock/advance?ms={}", MAX_ADVANCE_US / 1_000);
    assert_eq!(ask(&s, "POST", &most, "").status, 200);
    let answers = [most.as_str(), "/admin/clock/advance?ms=1"].map(|t| ask(&s, "POST", t, ""));
    assert_eq!(answers.map(|r| r.status), [400, 400]);
    assert_eq!(ask(&s, "POST", "/admin/clock/advance?ms=0", "").status, 200);
}
