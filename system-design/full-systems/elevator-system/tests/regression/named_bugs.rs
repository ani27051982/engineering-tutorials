//! One test per bug that is easy to bring back. Each name says the bug;
//! each test fails if the bug comes back.
//!
//! Author: Animesh Kumar Dubey

use crate::scenarios::{breakdown, power, sensor, starvation_run};
use elevator_system::car::{Car, CarState, Dir, Event, Refusal};
use elevator_system::election::{run_failover, FailoverConfig, Failure};
use elevator_system::fleet::{run_telemetry, Consumer, LinkConfig};
use elevator_system::http::Request;
use elevator_system::physics::CarSpec;
use elevator_system::server::{Service, ServiceConfig};
use elevator_system::study::{run_pattern, Config, SEED};
use elevator_system::traffic::Pattern;

fn req(method: &str, path: &str, body: &str) -> Request {
    Request {
        method: method.into(),
        path: path.into(),
        query: Vec::new(),
        headers: Vec::new(),
        body: body.as_bytes().to_vec(),
    }
}

#[test]
fn regression_car_departs_with_its_doors_open() {
    let mut car = Car::new(0, 0, 3.6, 0);
    car.apply(Event::OpenDoors, 3.6).unwrap();
    car.apply(Event::DoorsFullyOpen, 3.6).unwrap();
    assert_eq!(
        car.apply(Event::Depart(Dir::Up), 3.6),
        Err(Refusal::InvalidTransition(
            CarState::DoorsOpen,
            Event::Depart(Dir::Up)
        ))
    );
    assert_eq!(car.state, CarState::DoorsOpen);
}

#[test]
fn regression_boarding_checks_people_but_not_kilograms() {
    let spec = CarSpec::default();
    let mut car = Car::new(0, 0, 3.6, 0);
    car.apply(Event::OpenDoors, 3.6).unwrap();
    car.apply(Event::DoorsFullyOpen, 3.6).unwrap();
    assert_eq!(
        car.board(99, 75.0, &spec),
        Err(Refusal::DoorsNotOpen),
        "door position, not only state"
    );
    car.door = 1.0;
    // 16 heavy people fit by count (21) but not by mass (1,600 kg).
    let mut refused = None;
    for pid in 0..21 {
        if let Err(e) = car.board(pid, 100.0, &spec) {
            refused = Some((pid, e));
            break;
        }
    }
    assert_eq!(refused, Some((16, Refusal::OverCapacityKg)));
    assert!(car.load_kg <= spec.capacity_kg);
}

#[test]
fn regression_paused_controller_without_fencing_double_assigns_calls() {
    let pause = Failure::Pause {
        at_s: 200.0,
        for_s: 30.0,
    };
    let fenced = run_failover(FailoverConfig::new(pause));
    let unfenced = run_failover(FailoverConfig {
        fencing: false,
        ..FailoverConfig::new(pause)
    });
    assert!(
        fenced.stale_sent > 0,
        "the paused primary must wake up and send stale commands"
    );
    assert_eq!((fenced.stale_accepted, fenced.double_assigned), (0, 0));
    assert_eq!(fenced.stale_refused, fenced.stale_sent);
    assert!(
        unfenced.double_assigned > 0,
        "without fencing the old leader's commands land"
    );
    assert_eq!(
        fenced.duplicate_deliveries + unfenced.duplicate_deliveries,
        0
    );
}

#[test]
fn regression_crashed_controller_keeps_dispatching_until_the_next_tick() {
    // The crash endpoint once left the old token in the building, so the
    // dead controller still placed the next request.
    let svc = Service::new(ServiceConfig {
        speed: 0.0,
        ..ServiceConfig::default()
    });
    assert_eq!(
        svc.handle(&req("POST", "/v1/admin/clock/advance", r#"{"seconds":1}"#))
            .status,
        200
    );
    assert_eq!(
        svc.handle(&req("POST", "/v1/admin/controllers/ctl-a/crash", ""))
            .status,
        200
    );
    let r = svc.handle(&req(
        "POST",
        "/v1/destination-requests",
        r#"{"from":0,"to":9}"#,
    ));
    assert_eq!(r.status, 202);
    let body = r.body;
    assert!(
        body.contains("\"status\":\"waiting\"") && body.contains("\"car\":null"),
        "{body}"
    );
}

#[test]
fn regression_encoder_drift_opens_doors_off_level_without_plausibility_check() {
    let with = sensor(true);
    let without = sensor(false);
    assert_eq!(with["doors_opened_off_level"], 0);
    assert_eq!(with["car_state_at_end"], "out_of_service");
    assert!(without["doors_opened_off_level"].as_u64().unwrap() > 0);
}

#[test]
fn regression_all_cars_restart_on_the_generator_and_trip_it() {
    let one_at_a_time = power(true);
    let all_at_once = power(false);
    assert_eq!(one_at_a_time["generator_trips"], 0);
    assert!(
        one_at_a_time["all_cars_down_after_s"].as_f64().is_some(),
        "every car must reach the lobby"
    );
    assert_eq!(one_at_a_time["people_shut_in_after_15_min"], 0);
    assert!(all_at_once["generator_trips"].as_u64().unwrap() > 0);
}

#[test]
fn regression_closest_call_first_without_ageing_starves_the_top_floor() {
    let greedy = starvation_run(0.0);
    let aged = starvation_run(1.0);
    let worst = |v: &serde_json::Value| {
        v["top_floor_waits_s"]
            .as_array()
            .unwrap()
            .iter()
            .map(|w| w.as_f64().unwrap())
            .fold(0.0, f64::max)
    };
    assert!(worst(&greedy) > 900.0);
    assert!(worst(&aged) < 300.0);
}

#[test]
fn regression_hall_calls_lost_when_their_car_breaks_down() {
    let b = breakdown();
    assert!(b["calls_reassigned"].as_u64().unwrap() > 0);
    assert_eq!(b["everyone_delivered"], true);
    assert_eq!(b["duplicate_deliveries"], 0);
    assert_eq!(b["violations"], 0);
}

#[test]
fn regression_naive_telemetry_double_counts_duplicates_and_goes_back_in_time() {
    let cycles = [2600, 2700, 2500, 2800, 2650, 2550, 2750, 2600];
    let careful = run_telemetry(&cycles, LinkConfig::default(), Consumer::Careful);
    let naive = run_telemetry(&cycles, LinkConfig::default(), Consumer::Naive);
    assert_eq!(careful.cloud_door_cycles, careful.true_door_cycles);
    assert_eq!(careful.status_regressions, 0);
    assert!(naive.cloud_door_cycles > naive.true_door_cycles);
    assert!(naive.status_regressions > 0);
}

#[test]
fn regression_destination_dispatch_fills_cars_by_weight_and_strands_low_floors_at_down_peak() {
    // Planning 21 people per car while the kilogram limit stops boarding
    // earlier left people at low floors re-keying for over 15 minutes.
    let r = run_pattern(Config::Dd, Pattern::DownPeak, SEED).report;
    assert_eq!(r.delivered, r.passengers);
    assert!(r.wait_max_s < 400.0, "worst wait {}", r.wait_max_s);
    assert_eq!(r.violations, 0);
}
