//! `make load-test`: the comparison of every policy on every workload, the
//! failure test, then a short real HTTP run.
//!
//! ```text
//! cargo run --example loadtest              # everything
//! cargo run --example loadtest -- --sim     # only the simulations
//! ```
//!
//! The simulation numbers are those of `tests/regression/golden/loadtest.json`
//! and `failure.json`. The HTTP run's time depends on the machine; only its
//! correctness is checked, and the program exits with 1 if it fails.
//!
//! Author: Animesh Kumar Dubey

use cost_aware_eviction::loadtest::http_run;
use cost_aware_eviction::policy::PolicyKind;
use cost_aware_eviction::recovery::{measure, Incident};
use cost_aware_eviction::sim::{compare, Cell, MEMORY_SHARES, TRACE_READS};
use cost_aware_eviction::trace::Workload;

fn comparison(cells: &[Cell], share: u64) {
    println!("\nMemory = {share}% of the catalogue's bytes, flash = 4 x memory (simulated, admits everything)\n");
    println!(
        "{:<24}{:<11}{:>7}{:>8}{:>10}{:>8}{:>9}{:>8} |{:>7}{:>10}{:>11}",
        "workload",
        "policy",
        "hit %",
        "byte %",
        "db saved",
        "locks",
        "writes",
        "steps",
        "hit %",
        "db saved",
        "flash MB"
    );
    for c in cells.iter().filter(|c| c.memory_share == share) {
        let (m, f) = (&c.memory, &c.with_flash);
        println!(
            "{:<24}{:<11}{:>7.2}{:>8.2}{:>10.2}{:>8.1}{:>9.1}{:>8.1} |{:>7.2}{:>10.2}{:>11}",
            c.workload.as_str(),
            m.policy,
            m.hit_pct(),
            m.byte_hit_pct(),
            m.db_saved_pct(),
            m.locks_per_100_hits(),
            m.counter_writes_per_100_hits(),
            m.steps_per_100_evictions(),
            f.hit_pct(),
            f.db_saved_pct(),
            f.flash_written / 1_000_000
        );
    }
}

fn scans() {
    let capacity = Workload::Zipf.catalogue_bytes() / 10;
    println!("\nA scan of 10,000 rows against a cache of 2,000 items: worst drop in points / user reads until normal\n");
    for incident in [
        Incident::ScanAlone,
        Incident::ScanMixed,
        Incident::ScanTwice,
    ] {
        print!("{:<30}", incident.as_str());
        for kind in PolicyKind::ALL {
            let r = measure(kind, capacity, None, incident);
            let back = r
                .reads_to_recover
                .map_or("> 60000".into(), |n| n.to_string());
            print!("{:>11} {:>4.1} / {:<7}", r.policy, r.worst_drop_pts, back);
        }
        println!();
    }
}

fn main() {
    println!(
        "Simulation (virtual clock, deterministic): {TRACE_READS} reads per workload, 20,000 catalogue items.\n\
         locks, writes: exclusive locks and counter writes per 100 memory hits; steps: queue steps per 100 evictions."
    );
    let cells = compare();
    for share in MEMORY_SHARES {
        comparison(&cells, share);
    }
    scans();
    if std::env::args().any(|a| a == "--sim") {
        return;
    }
    println!("\nReal HTTP run on 127.0.0.1:0: 8 clients x 250 requests per policy (time depends on the machine)\n");
    let mut correct = true;
    for kind in [PolicyKind::Lru, PolicyKind::S3Fifo, PolicyKind::Gdsf] {
        let r = http_run(kind, 8, 250).expect("the HTTP run could not start");
        let [memory, flash, db] = r.by_source;
        println!(
            "{:<9} reads {} (memory {memory}, flash {flash}, db {db}), writes {}, missing {}, errors {}, exclusive locks {}, {} ms -> {}",
            kind.as_str(),
            r.reads,
            r.writes,
            r.missing,
            r.errors,
            r.exclusive_locks,
            r.elapsed_ms,
            if r.is_correct() { "OK" } else { "FAILED" }
        );
        correct &= r.is_correct();
    }
    std::process::exit(i32::from(!correct));
}
