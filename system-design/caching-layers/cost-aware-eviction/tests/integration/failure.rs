//! The failure test: a scan that flushes a plain LRU cache, and the loss of
//! the flash tier. First over HTTP on a small cache, then on the virtual
//! clock with the time each policy needs to recover.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{small, start};
use cost_aware_eviction::flash::{Admission, FlashConfig};
use cost_aware_eviction::policy::PolicyKind;
use cost_aware_eviction::recovery::{measure, Incident, Recovery, FLASH_DOWN};

/// Hot items still in memory after a scan of 300 cold items over HTTP. The
/// cache holds 100 items; the hot set is 50 items, each read four times.
fn hot_items_left(kind: PolicyKind) -> usize {
    let mut cfg = small(kind);
    cfg.flash = None;
    let s = start(&cfg);
    for id in 1..=350 {
        s.write(id, 10, 1_000);
    }
    for _ in 0..4 {
        (1..=50).for_each(|id| drop(s.read(id)));
    }
    (51..=350).for_each(|id| drop(s.read(id)));
    (1..=50)
        .filter(|id| s.json(&format!("/inspect/{id}"))["memory"] == true)
        .count()
}

#[test]
fn a_scan_over_http_flushes_lru_and_gdsf_but_not_the_filters() {
    assert_eq!(hot_items_left(PolicyKind::Lru), 0);
    // With equal sizes and costs a read lifts a GDSF item by one step, and
    // every 50 cold items that pass through the other half of the cache lift
    // the clock by one: 300 of them outrank four reads.
    assert_eq!(hot_items_left(PolicyKind::Gdsf), 0);
    for kind in [PolicyKind::WTinyLfu, PolicyKind::Sieve, PolicyKind::S3Fifo] {
        let left = hot_items_left(kind);
        assert!(left >= 49, "{} kept {left} of 50", kind.as_str());
    }
}

#[test]
fn losing_flash_over_http_costs_hits_and_never_wrong_answers() {
    let s = start(&small(PolicyKind::Lru));
    for id in 1..=5 {
        s.write(id, 600, 1_000);
        s.read(id);
    }
    assert_eq!(
        (s.read(1), s.metric("cae_flash_up", "")),
        ("flash".into(), 1.0)
    );
    let (status, _, body) = s.call("POST", "/admin/flash/fail", "");
    assert_eq!((status, body.as_str()), (200, "{\"flash_up\":false}"));
    assert_eq!(s.metric("cae_flash_up", ""), 0.0);
    assert_eq!(s.metric("cae_flash_used_bytes", ""), 0.0);
    // Reads go to the database; a write during the outage is not lost.
    assert_eq!(s.read(2), "db");
    assert_eq!(s.write(3, 5, 1_000)["version"], 3);
    assert!(s.metric("cae_flash_offers_total", "down") >= 1.0);
    let (_, _, body) = s.call("POST", "/admin/flash/recover", "");
    assert_eq!(body, "{\"flash_up\":true}");
    // The new device is empty, so no value from before the outage returns.
    assert_eq!(
        (s.read(3), s.call("GET", "/items/3", "").2),
        ("db".into(), "xxxxx".into())
    );
    assert_eq!((s.read(4), s.read(2)), ("db".into(), "flash".into()));
}

const ITEMS_2000: u64 = 2_000_000;

fn scan(kind: PolicyKind, incident: Incident) -> Recovery {
    measure(kind, ITEMS_2000, None, incident)
}

#[test]
fn a_scan_costs_lru_a_quarter_of_its_hits_and_thousands_of_reads() {
    for incident in [Incident::ScanAlone, Incident::ScanMixed] {
        let lru = scan(PolicyKind::Lru, incident);
        assert!(lru.worst_drop_pts > 15.0, "{lru:?}");
        assert!(lru.reads_to_recover.is_some_and(|n| n >= 3_000), "{lru:?}");
        for kind in [PolicyKind::Sieve, PolicyKind::S3Fifo] {
            let r = scan(kind, incident);
            assert_eq!(r.reads_to_recover, Some(0), "{}", r.policy);
            assert!(r.worst_drop_pts < 1.0, "{r:?}");
        }
    }
}

#[test]
fn reading_each_row_twice_defeats_the_one_bit_of_sieve() {
    let sieve = scan(PolicyKind::Sieve, Incident::ScanTwice);
    let lru = scan(PolicyKind::Lru, Incident::ScanTwice);
    let s3 = scan(PolicyKind::S3Fifo, Incident::ScanTwice);
    assert!(sieve.worst_drop_pts > lru.worst_drop_pts + 5.0);
    assert_eq!(sieve.reads_to_recover, None, "not within the run");
    assert_eq!(s3.reads_to_recover, Some(0), "one re-read is not enough");
}

#[test]
fn losing_flash_hurts_until_it_has_been_refilled() {
    let flash = |admission| {
        Some(FlashConfig {
            capacity: 4_000_000,
            admission,
            budget_per_day: None,
            remember: 20_000,
        })
    };
    for kind in PolicyKind::ALL {
        let r = measure(kind, 1_000_000, flash(Admission::All), Incident::FlashLoss);
        assert!(r.worst_drop_pts > 10.0, "{r:?}");
        let back = r.reads_to_recover.expect("it refills within the run");
        assert!(back > FLASH_DOWN, "{}: back after {back}", r.policy);
    }
    // The rule that writes least is the slowest to refill.
    let r = measure(
        PolicyKind::Lru,
        1_000_000,
        flash(Admission::Reread),
        Incident::FlashLoss,
    );
    assert_eq!(r.reads_to_recover, None);
}
