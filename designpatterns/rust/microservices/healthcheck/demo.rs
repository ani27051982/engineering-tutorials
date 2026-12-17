//! Runnable demo of the Health Check lesson: liveness and readiness reports
//! built from critical and non-critical component checks, cached for a TTL.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_healthcheck
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use std::cell::Cell;

use designpatterns::microservices::healthcheck::{
    CheckResult, HealthChecker, HealthReport, ManualClock,
};

fn print(label: &str, report: &HealthReport) {
    let parts: Vec<String> = report
        .components
        .values()
        .map(|c| {
            format!(
                "{}={}{}",
                c.name,
                c.status,
                if c.critical { "*" } else { "" }
            )
        })
        .collect();
    println!(
        "{label} -> {} (HTTP {}) {:?}",
        report.status, report.http_status, parts
    );
}

/// Reports UP, then DEGRADED when a non-critical check fails, DOWN when a
/// critical one fails (after the cache TTL), and shows registration errors.
fn main() {
    println!("== Health Check ==");

    let db_up = Cell::new(true);
    let db_checks = Cell::new(0);
    let recs_up = Cell::new(true);
    let clock = ManualClock::new(0);
    let mut health = HealthChecker::new(clock.clone(), 5_000);
    let _ = health.register("database", true, || {
        db_checks.set(db_checks.get() + 1);
        if db_up.get() {
            Ok(CheckResult::up("pool 3/10"))
        } else {
            Ok(CheckResult::down("connection refused"))
        }
    });
    let _ = health.register("recommendations", false, || {
        if recs_up.get() {
            Ok(CheckResult::up(""))
        } else {
            Err("engine timeout".to_string())
        }
    });
    println!("register database (critical *), recommendations; ttl 5000 ms");

    print("readiness() t=0", &health.readiness());
    // Liveness only asks "is the process alive?", never the dependencies.
    print("liveness() t=0", &health.liveness());

    recs_up.set(false);
    clock.advance(5_000);
    print(
        "recommendations fail, t=5000 readiness()",
        &health.readiness(),
    );

    // Results are cached for the TTL so probes can't hammer the database.
    db_up.set(false);
    clock.advance(1_000);
    print(
        "database down, t=6000 (cached) readiness()",
        &health.readiness(),
    );
    clock.advance(4_000);
    print("t=10000 (cache expired) readiness()", &health.readiness());
    println!(
        "database check ran {} times for 4 readiness calls",
        db_checks.get()
    );
    print("liveness() t=10000", &health.liveness());

    // Error paths.
    println!(
        "register(\"\") -> {:?}",
        health
            .register("", false, || Ok(CheckResult::up("")))
            .map_err(|e| e.to_string())
    );
    println!(
        "register(\"database\") again -> {:?}",
        health
            .register("database", true, || Ok(CheckResult::up("")))
            .map_err(|e| e.to_string())
    );
}
