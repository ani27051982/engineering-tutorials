//! Compare every scenario with its checked-in golden file, and pin the
//! numbers the README and the diagrams quote.
//!
//! Author: Animesh Kumar Dubey

use crate::scenarios;
use serde_json::Value;
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::OnceLock;

/// Every scenario, run once for all the tests here.
fn all() -> &'static [(&'static str, Value)] {
    static ALL: OnceLock<Vec<(&'static str, Value)>> = OnceLock::new();
    ALL.get_or_init(scenarios::all)
}

fn by_name() -> HashMap<&'static str, &'static Value> {
    all().iter().map(|(n, v)| (*n, v)).collect()
}

fn golden_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("tests")
        .join("regression")
        .join("golden")
}

fn f(v: &Value) -> f64 {
    v.as_f64().unwrap_or_else(|| panic!("not a number: {v}"))
}

fn run<'a>(runs: &'a Value, pattern: &str, config: &str) -> &'a Value {
    runs.as_array()
        .unwrap()
        .iter()
        .find(|r| r["pattern"] == pattern && r["config"] == config)
        .unwrap_or_else(|| panic!("no run {pattern} / {config}"))
}

fn row<'a>(rows: &'a Value, key: &str, name: &str) -> &'a Value {
    rows.as_array()
        .unwrap()
        .iter()
        .find(|r| r[key] == name)
        .unwrap_or_else(|| panic!("no row {name}"))
}

#[test]
fn every_scenario_matches_its_golden_file() {
    assert_eq!(all().len(), 7);
    for (name, actual) in all() {
        let path = golden_dir().join(format!("{name}.json"));
        let text = std::fs::read_to_string(&path)
            .unwrap_or_else(|e| panic!("{}: {e} (run `make golden`)", path.display()));
        let expected: Value = serde_json::from_str(&text).unwrap();
        assert_eq!(actual, &expected, "{name}.json differs from the scenario; run `make golden` only if the change is intended");
    }
}

#[test]
fn no_stray_golden_files() {
    let names: Vec<String> = all().iter().map(|(n, _)| format!("{n}.json")).collect();
    for entry in std::fs::read_dir(golden_dir()).unwrap() {
        let file = entry.unwrap().file_name().into_string().unwrap();
        assert!(
            names.contains(&file),
            "{file} is not produced by any scenario"
        );
    }
}

/// Worked example 1: one car (README "How it works", docs/algorithms.png).
#[test]
fn golden_numbers_car_trip() {
    let g = by_name();
    let t = &g["car_trip"];
    let full = &t["motion"][4];
    assert_eq!(
        (full["floors"].as_u64(), f(&full["seconds"])),
        (Some(39), 33.1)
    );
    let refusals: Vec<&str> = t["refusals"]
        .as_array()
        .unwrap()
        .iter()
        .map(|r| r["result"].as_str().unwrap())
        .collect();
    assert!(refusals.contains(&"DoorsNotClosed") && refusals.contains(&"OverCapacityKg"));
    // Empty car going up: the counterweight is heavier, the motor brakes
    // and gives energy back.
    assert_eq!(f(&t["energy"][0]["up"]["kwh_regenerated"]), 0.158);
    assert_eq!(f(&t["energy"][2]["up"]["kwh_drawn"]), 0.461);
    assert_eq!(t["violations"], 0);
}

/// Worked example 2: the algorithms on the same traffic (docs/algorithms.png).
#[test]
fn golden_numbers_dispatch_comparison() {
    let g = by_name();
    let runs = &g["dispatch_comparison"]["runs"];
    assert_eq!(runs.as_array().unwrap().len(), 25);
    for r in runs.as_array().unwrap() {
        assert_eq!(r["delivered"], r["passengers"], "{r}");
        assert_eq!(r["violations"], 0, "{r}");
    }
    // Heavy up-peak: destination dispatch more than halves the average wait
    // of collective control and carries the most people.
    let dd = run(runs, "heavy up-peak", "destination dispatch");
    let col = run(runs, "heavy up-peak", "collective (LOOK)");
    assert!(f(&dd["wait_avg_s"]) * 2.0 < f(&col["wait_avg_s"]));
    assert_eq!(
        (dd["hc5_peak"].as_u64(), col["hc5_peak"].as_u64()),
        (Some(230), Some(193))
    );
    // Nearest car is worst on the tail at lunch; ETD wins interfloor.
    assert!(f(&run(runs, "lunch", "nearest car")["wait_p99_s"]) > 300.0);
    assert_eq!(
        g["dispatch_comparison"]["best"][4]["lowest_avg_wait"],
        "ETD"
    );
}

/// Worked example 3: starvation and parking.
#[test]
fn golden_numbers_fairness_and_parking() {
    let g = by_name();
    let s = &g["fairness_and_parking"]["starvation"]["runs"];
    assert!(f(&s[0]["top_floor_waits_s"][0]) > 1200.0);
    assert!(s[1]["top_floor_waits_s"]
        .as_array()
        .unwrap()
        .iter()
        .all(|w| f(w) < 300.0));
    let p = &g["fairness_and_parking"]["parking"]["runs"];
    assert_eq!(
        (
            f(&row(p, "parking", "none")["lobby_wait_avg_s"]),
            f(&row(p, "parking", "lobby")["lobby_wait_avg_s"])
        ),
        (12.1, 6.0)
    );
}

/// Worked example 4: failures inside one building.
#[test]
fn golden_numbers_failures() {
    let g = by_name();
    let x = &g["failures"];
    assert_eq!(x["breakdown"]["people_released"], 6);
    assert_eq!(x["breakdown"]["everyone_delivered"], true);
    assert_eq!(x["sensor_fault"][0]["doors_opened_off_level"], 0);
    assert_eq!(x["sensor_fault"][1]["doors_opened_off_level"], 38);
    assert_eq!(f(&x["power_loss"][0]["all_cars_down_after_s"]), 163.8);
    assert_eq!(x["power_loss"][1]["generator_trips"], 30);
    assert_eq!(x["fire_recall"][1]["recall_floor"], 2);
    assert_eq!(x["fire_recall"][0]["doors_opened_on_fire_floor"], 0);
}

/// Worked example 5: controller failover (deep dive, docs/scaling.png).
#[test]
fn golden_numbers_controller_failover() {
    let g = by_name();
    let c = &g["controller_failover"]["cases"];
    let crash = row(c, "case", "primary crashes at 200 s");
    assert_eq!(f(&crash["leaderless_s"]), 2.5);
    let fenced = row(c, "case", "primary pauses 30 s at 200 s, fencing on");
    assert_eq!(
        (
            fenced["stale_refused"].as_u64(),
            fenced["double_assigned_calls"].as_u64()
        ),
        (Some(8), Some(0))
    );
    let unfenced = row(c, "case", "primary pauses 30 s at 200 s, fencing off");
    assert_eq!(
        (
            unfenced["stale_accepted"].as_u64(),
            unfenced["double_assigned_calls"].as_u64()
        ),
        (Some(8), Some(7))
    );
    assert_eq!(
        row(c, "case", "store unreachable 1.5 s, 3 s lease")["grants"]
            .as_array()
            .unwrap()
            .len(),
        1
    );
}

/// Worked example 6: the fleet and capacity (docs/scaling.png).
#[test]
fn golden_numbers_fleet_and_capacity() {
    let g = by_name();
    let x = &g["fleet_and_capacity"];
    let t = &x["telemetry_one_building_one_day"];
    assert_eq!(
        t["careful"]["cloud_door_cycles"],
        t["careful"]["true_door_cycles"]
    );
    assert_eq!(
        t["careful_with_500_event_edge_buffer"]["cloud_door_cycles"],
        t["careful"]["true_door_cycles"]
    );
    assert!(f(&t["naive"]["cloud_door_cycles"]) > f(&t["naive"]["true_door_cycles"]));
    assert!(f(&x["grow_4_to_5_nodes_keys_moved"]["hash_mod_n"]) > 0.75);
    assert!(f(&x["grow_4_to_5_nodes_keys_moved"]["partition_table"]) < 0.25);
    let m = &x["capacity"]["round_trip_model_8_cars"];
    assert_eq!(
        (
            f(&m["rtt_s"]),
            f(&m["interval_s"]),
            f(&m["hc5_pct_of_population"])
        ),
        (192.1, 24.0, 6.4)
    );
    // 3,120 people: one bank of 8 cars cannot meet the 12% target.
    assert!(x["capacity"]["plans"][1]["plans"][0]["total_cars"].is_null());
    assert_eq!(x["capacity"]["plans"][1]["plans"][1]["total_cars"], 14);
}

/// The deterministic load test (README "Going deeper").
#[test]
fn golden_numbers_loadtest() {
    let g = by_name();
    let rows = &g["loadtest"]["rows"];
    for r in rows.as_array().unwrap() {
        assert_eq!(
            (r["passengers"].as_u64(), r["delivered"].as_u64()),
            (Some(17556), Some(17556)),
            "{r}"
        );
        assert_eq!(r["violations"], 0);
    }
    assert!(
        f(&row(rows, "config", "ETD")["wait_avg_s"])
            < f(&row(rows, "config", "nearest car")["wait_avg_s"])
    );
    assert!(f(&row(rows, "config", "destination dispatch")["wait_p99_s"]) < 130.0);
}
