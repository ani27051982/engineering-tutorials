//! Every endpoint of the service over real HTTP.
//!
//! Author: Animesh Kumar Dubey

use crate::support::*;

#[test]
fn health_answers_ok() {
    let r = start();
    let (s, v) = json(&r, "GET", "/health", &[], "");
    assert_eq!(s, 200);
    assert_eq!(v["status"], "ok");
}

#[test]
fn a_destination_request_gets_a_car_and_arrives() {
    let r = start();
    advance(&r, 1.0); // ctl-a takes the lease
    let v = request(&r, "k-1", 0, 25);
    assert_eq!(v["id"], "dr-000001");
    assert_eq!(v["status"], "assigned");
    assert!(v["car"].as_str().is_some_and(|c| c.len() == 1));
    advance(&r, 120.0);
    let (s, v) = json(&r, "GET", "/v1/destination-requests/dr-000001", &[], "");
    assert_eq!(s, 200);
    assert_eq!(v["status"], "delivered");
    let journey = v["journey_s"]
        .as_str()
        .map(|x| x.parse::<f64>().unwrap())
        .or(v["journey_s"].as_f64())
        .unwrap();
    // 25 floors at 5 m/s plus doors: well under a minute, well over 20 s.
    assert!(journey > 20.0 && journey < 60.0, "{v}");
}

#[test]
fn retries_with_the_same_key_return_the_same_request() {
    let r = start();
    advance(&r, 1.0);
    let a = request(&r, "kiosk-7:42", 0, 12);
    let b = request(&r, "kiosk-7:42", 0, 12);
    assert_eq!(a["id"], b["id"]);
    assert_eq!(b["duplicate"], true);
    let (s, _) = json(
        &r,
        "POST",
        "/v1/destination-requests",
        &[("Idempotency-Key", "kiosk-7:42")],
        r#"{"from":0,"to":13}"#,
    );
    assert_eq!(s, 409, "same key, different trip");
    let st = until_all_arrived(&r, 600.0);
    assert_eq!(st["requests"], 1);
    assert_eq!(st["delivered"], 1);
}

#[test]
fn people_going_the_same_way_share_a_car() {
    let r = start();
    advance(&r, 1.0);
    let cars: Vec<String> = (0..4)
        .map(|k| {
            request(&r, &format!("g{k}"), 0, 30)["car"]
                .as_str()
                .unwrap()
                .to_string()
        })
        .collect();
    assert!(
        cars.iter().all(|c| c == &cars[0]),
        "destination dispatch groups one destination: {cars:?}"
    );
    let other = request(&r, "g-other", 0, 5);
    assert_ne!(
        other["car"].as_str().unwrap(),
        cars[0],
        "a different floor goes to another idle car"
    );
    until_all_arrived(&r, 600.0);
}

#[test]
fn hall_and_car_calls_move_a_car() {
    let r = start();
    advance(&r, 1.0);
    let (s, v) = json(
        &r,
        "POST",
        "/v1/hall-calls",
        &[],
        r#"{"floor":9,"direction":"down"}"#,
    );
    assert_eq!((s, v["new"].as_bool()), (202, Some(true)));
    let (s, v) = json(
        &r,
        "POST",
        "/v1/hall-calls",
        &[],
        r#"{"floor":9,"direction":"down"}"#,
    );
    assert_eq!(
        (s, v["new"].as_bool()),
        (202, Some(false)),
        "a lit button stays one call"
    );
    advance(&r, 40.0);
    let st = status(&r);
    let at9 = st["cars"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|c| c["floor"] == 9)
        .count();
    assert_eq!(at9, 1, "one car answered: {st}");
    let (s, _) = json(&r, "POST", "/v1/cars/B/car-calls", &[], r#"{"floor":3}"#);
    assert_eq!(s, 202);
    advance(&r, 30.0);
    let (_, b) = json(&r, "GET", "/v1/cars/B", &[], "");
    assert_eq!(b["floor"], 3);
    assert_eq!(b["state"], "idle");
}

#[test]
fn bad_requests_get_clear_errors() {
    let r = start();
    let cases: [(&str, &str, &str, u16); 10] = [
        ("POST", "/v1/destination-requests", r#"{"from":0}"#, 400),
        (
            "POST",
            "/v1/destination-requests",
            r#"{"from":0,"to":40}"#,
            400,
        ),
        (
            "POST",
            "/v1/destination-requests",
            r#"{"from":4,"to":4}"#,
            400,
        ),
        ("POST", "/v1/destination-requests", "not json", 400),
        (
            "POST",
            "/v1/hall-calls",
            r#"{"floor":39,"direction":"up"}"#,
            400,
        ),
        (
            "POST",
            "/v1/hall-calls",
            r#"{"floor":3,"direction":"sideways"}"#,
            400,
        ),
        ("GET", "/v1/destination-requests/dr-999999", "", 404),
        ("GET", "/v1/cars/Q", "", 404),
        ("DELETE", "/v1/status", "", 405),
        ("GET", "/nope", "", 404),
    ];
    for (m, path, body, want) in cases {
        let (s, _, b) = call(&r, m, path, &[], body);
        assert_eq!(s, want, "{m} {path} {body}: {b}");
        if s != 405 {
            assert!(b.contains("\"error\""), "{b}");
        }
    }
    let (s, _, _) = call(
        &r,
        "POST",
        "/v1/destination-requests",
        &[("Idempotency-Key", "bad key!")],
        r#"{"from":0,"to":3}"#,
    );
    assert_eq!(s, 400);
}

#[test]
fn status_shows_every_car_and_the_controllers() {
    let r = start();
    advance(&r, 2.0);
    let st = status(&r);
    assert_eq!(st["cars"].as_array().unwrap().len(), 8);
    assert_eq!(st["leader"], "ctl-a");
    assert_eq!(st["fencing_token"], 1);
    assert_eq!(st["mode"], "normal");
    assert_eq!(st["controllers"][1]["name"], "ctl-b");
    assert!(st["controllers"][1]["token"].is_null());
}
