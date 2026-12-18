//! Failures injected through the operator API.
//!
//! Author: Animesh Kumar Dubey

use crate::support::*;

fn post(r: &Running, path: &str, body: &str) -> u16 {
    call(r, "POST", path, &[], body).0
}

#[test]
fn a_breakdown_moves_its_passengers_to_other_cars() {
    let r = start();
    advance(&r, 1.0);
    for k in 0..6 {
        request(&r, &format!("b{k}"), 0, 20 + k);
    }
    let car = request(&r, "b-last", 0, 30)["car"]
        .as_str()
        .unwrap()
        .to_string();
    advance(&r, 8.0); // doors closed, car moving up
    assert_eq!(
        post(&r, &format!("/v1/admin/cars/{car}/breakdown"), ""),
        200
    );
    assert_eq!(
        post(&r, &format!("/v1/admin/cars/{car}/breakdown"), ""),
        409
    );
    // Repair is refused until the rescue has parked the car.
    let mut repaired = false;
    for _ in 0..60 {
        if post(&r, &format!("/v1/admin/cars/{car}/repair"), "") == 200 {
            repaired = true;
            break;
        }
        advance(&r, 1.0);
    }
    assert!(repaired, "the rescue parks the car within a minute");
    let st = until_all_arrived(&r, 900.0);
    assert_eq!(st["delivered"], 7);
    assert_eq!(st["duplicate_deliveries"], 0);
    assert_eq!(st["invariant_violations"], 0);
}

#[test]
fn the_standby_takes_over_when_the_primary_crashes() {
    let r = start();
    advance(&r, 1.0);
    assert_eq!(post(&r, "/v1/admin/controllers/ctl-a/crash", ""), 200);
    // Calls made while nobody dispatches wait; nothing is lost.
    let v = request(&r, "during-gap", 0, 15);
    assert_eq!(v["status"], "waiting", "{v}");
    advance(&r, 5.0);
    let st = status(&r);
    assert_eq!(st["leader"], "ctl-b");
    assert_eq!(st["fencing_token"], 2);
    let st = until_all_arrived(&r, 300.0);
    assert_eq!(st["delivered"], 1);
    // The old primary comes back as a standby; ctl-b keeps the lease.
    assert_eq!(post(&r, "/v1/admin/controllers/ctl-a/restart", ""), 200);
    advance(&r, 10.0);
    assert_eq!(status(&r)["leader"], "ctl-b");
    assert_eq!(post(&r, "/v1/admin/controllers/ctl-z/crash", ""), 404);
}

#[test]
fn a_drifting_encoder_is_caught_and_the_car_taken_out_of_service() {
    let r = start();
    advance(&r, 1.0);
    let car = request(&r, "s0", 0, 30)["car"]
        .as_str()
        .unwrap()
        .to_string();
    assert_eq!(
        post(
            &r,
            &format!("/v1/admin/cars/{car}/sensor-fault?drift_mm_per_m=5"),
            ""
        ),
        200
    );
    let st = until_all_arrived(&r, 600.0);
    assert_eq!(st["invariant_violations"], 0);
    let (_, c) = json(&r, "GET", &format!("/v1/cars/{car}"), &[], "");
    assert_eq!(c["state"], "out_of_service", "{c}");
    let (_, _, m) = call(&r, "GET", "/metrics", &[], "");
    assert!(m.contains("elevator_sensor_faults_detected_total 1"), "{m}");
}

#[test]
fn fire_recall_parks_every_car_and_refuses_new_trips() {
    let r = start();
    advance(&r, 1.0);
    request(&r, "f0", 0, 30);
    advance(&r, 10.0);
    assert_eq!(post(&r, "/v1/admin/fire", r#"{"floor":12}"#), 200);
    let (s, _, _) = call(
        &r,
        "POST",
        "/v1/destination-requests",
        &[],
        r#"{"from":3,"to":0}"#,
    );
    assert_eq!(s, 503);
    advance(&r, 60.0);
    let st = status(&r);
    assert_eq!(st["mode"], "fire");
    for c in st["cars"].as_array().unwrap() {
        assert_eq!(c["floor"], 0, "{c}");
        assert_eq!(c["state"], "fire_service");
    }
    assert_eq!(post(&r, "/v1/admin/fire/reset", ""), 200);
    advance(&r, 30.0);
    let st = status(&r);
    assert_eq!(st["mode"], "normal");
    assert_eq!(st["invariant_violations"], 0);
    let (_, d) = json(&r, "GET", "/v1/destination-requests/dr-000001", &[], "");
    assert_eq!(d["status"], "evacuated", "let out at the recall floor: {d}");
}

#[test]
fn power_loss_brings_cars_down_and_service_returns() {
    let r = start();
    advance(&r, 1.0);
    for k in 0..4 {
        request(&r, &format!("p{k}"), 0, 30 + k);
    }
    advance(&r, 10.0);
    assert_eq!(post(&r, "/v1/admin/power", r#"{"on":false}"#), 200);
    assert_eq!(post(&r, "/v1/admin/power", r#"{"on":false}"#), 409);
    advance(&r, 240.0);
    assert_eq!(status(&r)["mode"], "power");
    assert_eq!(post(&r, "/v1/admin/power", r#"{"on":true}"#), 200);
    let st = until_all_arrived(&r, 900.0);
    assert_eq!(st["mode"], "normal");
    assert_eq!(
        st["delivered"], 4,
        "people let out at the lobby key their floor again"
    );
    assert_eq!(st["invariant_violations"], 0);
}
