//! Fixture replay for the resilience lessons: bulkhead, ratelimiter,
//! timeout, fallback and healthcheck. Every result is turned into the JSON
//! value the fixture expects (`"error"` for a failure) and compared whole.
//!
//! Author: Animesh Kumar Dubey

use std::cell::{Cell, RefCell};
use std::collections::HashMap;
use std::rc::Rc;

use serde_json::{json, Map, Value};

use crate::fixtures::{cases, load, name, u64_of};
use designpatterns::microservices::bulkhead::{BulkheadError, BulkheadRegistry};
use designpatterns::microservices::fallback::FallbackChain;
use designpatterns::microservices::healthcheck::{CheckResult, HealthChecker};
use designpatterns::microservices::ratelimiter::RateLimiter;
use designpatterns::microservices::timeout::{
    Deadline, ManualClock, SimulatedDownstream, TimeoutError,
};

const ERROR: &str = "error";

/// A JSON integer as `usize`; a negative limit is the "invalid config" error
/// (Rust's unsigned limits cannot even hold it).
fn limit(v: &Value) -> Result<usize, BulkheadError> {
    v.as_u64()
        .map(|n| n as usize)
        .ok_or(BulkheadError::InvalidConfig)
}

fn bulkhead_op(reg: &mut BulkheadRegistry, op: &[Value]) -> Result<Value, BulkheadError> {
    let bh = op[1].as_str().unwrap();
    if op[0] == "register" {
        reg.register(bh, limit(&op[2])?, limit(&op[3])?)?;
        return Ok(Value::Null);
    }
    let b = reg.get_mut(bh)?;
    Ok(match op[0].as_str().unwrap() {
        "acquire" => json!(b.acquire(op[2].as_str().unwrap())?.as_str()),
        "release" => json!(b.release(op[2].as_str().unwrap())?),
        "active" => json!(b.active_count()),
        "queued" => json!(b.queued_count()),
        "rejected" => json!(b.rejected_count()),
        "saturated" => json!(b.is_saturated()),
        other => panic!("unknown op {other}"),
    })
}

#[test]
fn bulkhead_fixture() {
    let fixture = load("bulkhead");
    for case in cases(&fixture) {
        let mut reg = BulkheadRegistry::new();
        let ops = case["ops"].as_array().unwrap();
        for (i, op) in ops.iter().enumerate() {
            let got = bulkhead_op(&mut reg, op.as_array().unwrap()).unwrap_or(json!(ERROR));
            assert_eq!(got, case["expected"][i], "{}: op {i} {op}", name(case));
        }
    }
}

#[test]
fn ratelimiter_fixture() {
    let fixture = load("ratelimiter");
    for case in cases(&fixture) {
        let clock = ManualClock::new(0);
        let args = &case["args"];
        let mut limiter = RateLimiter::new(
            u64_of(args, "capacity"),
            u64_of(args, "refill_per_second"),
            clock.clone(),
        )
        .unwrap();
        for (i, op) in case["ops"].as_array().unwrap().iter().enumerate() {
            clock.set(op[1].as_u64().unwrap());
            let key = op[2].as_str().unwrap();
            let got = match op[0].as_str().unwrap() {
                "try_acquire" => limiter.try_acquire(key).map(|d| {
                    json!({"allowed": d.allowed, "retry_after_ms": d.retry_after_ms, "remaining": d.remaining})
                }),
                "set_override" => limiter
                    .set_override(key, op[3].as_u64().unwrap(), op[4].as_u64().unwrap())
                    .map(|()| Value::Null),
                other => panic!("unknown op {other}"),
            }
            .unwrap_or(json!(ERROR));
            assert_eq!(got, case["expected"][i], "{}: op {i} {op}", name(case));
        }
    }
}

#[test]
fn timeout_fixture() {
    let fixture = load("timeout");
    for case in cases(&fixture) {
        let clock = ManualClock::new(0);
        let deadline = Deadline::new(clock.clone(), u64_of(case, "budget_ms"));
        for (i, call) in case["calls"].as_array().unwrap().iter().enumerate() {
            let downstream =
                SimulatedDownstream::new(clock.clone(), u64_of(call, "duration_ms"), ());
            let given = Cell::new(0);
            let outcome = deadline.call(
                |t| {
                    given.set(t);
                    downstream.call(t)
                },
                call["timeout_ms"].as_u64(),
            );
            let result = match outcome {
                Ok(()) => "ok",
                Err(TimeoutError::CallTimeout { .. }) => "timeout",
                Err(TimeoutError::DeadlineExceeded) => "skipped",
                Err(e) => panic!("{}: unexpected {e}", name(case)),
            };
            let got = json!({"result": result, "timeout_ms": given.get(), "remaining_ms": deadline.remaining_ms()});
            assert_eq!(got, case["expected"][i], "{}: call {i}", name(case));
        }
    }
}

#[test]
fn fallback_fixture() {
    let fixture = load("fallback");
    for case in cases(&fixture) {
        // What the scripted primary answers next: Some(value) or None (fail).
        let next: Rc<RefCell<Option<String>>> = Rc::default();
        let primary_next = Rc::clone(&next);
        let mut chain = FallbackChain::new(move |_: &str| {
            primary_next
                .borrow()
                .clone()
                .ok_or("recommendation engine down")
        });
        if let Some(default) = case["default"].as_str() {
            let default = default.to_string();
            chain = chain.with_default(move || Ok::<_, String>(default.clone()));
        }
        for (i, req) in case["requests"].as_array().unwrap().iter().enumerate() {
            *next.borrow_mut() =
                (req["primary"] == "ok").then(|| req["value"].as_str().unwrap().to_string());
            let got = chain
                .get(req["key"].as_str().unwrap())
                .map(|r| json!({"value": r.value, "source": r.source.as_str()}))
                .unwrap_or(json!(ERROR));
            assert_eq!(got, case["expected"][i], "{}: request {i}", name(case));
        }
    }
}

#[test]
fn healthcheck_fixture() {
    let fixture = load("healthcheck");
    for case in cases(&fixture) {
        let clock = ManualClock::new(0);
        let live = Rc::new(Cell::new(true));
        let scripted: Rc<RefCell<HashMap<String, String>>> = Rc::default();
        let runs: Rc<RefCell<HashMap<String, u64>>> = Rc::default();
        let probe_live = Rc::clone(&live);
        let mut checker = HealthChecker::new(clock.clone(), u64_of(case, "ttl_ms"))
            .with_liveness_probe(move || {
                Ok(if probe_live.get() {
                    CheckResult::up("")
                } else {
                    CheckResult::down("process broken")
                })
            });
        for component in case["components"].as_array().unwrap() {
            let comp_name = component[0].as_str().unwrap().to_string();
            scripted.borrow_mut().insert(comp_name.clone(), "UP".into());
            runs.borrow_mut().insert(comp_name.clone(), 0);
            let (scripted, runs, n) = (Rc::clone(&scripted), Rc::clone(&runs), comp_name.clone());
            checker
                .register(&comp_name, component[1].as_bool().unwrap(), move || {
                    *runs.borrow_mut().get_mut(&n).unwrap() += 1;
                    match scripted.borrow()[&n].as_str() {
                        "UP" => Ok(CheckResult::up("ok")),
                        "DOWN" => Ok(CheckResult::down("scripted down")),
                        _ => Err("check crashed".to_string()),
                    }
                })
                .unwrap();
        }
        for (i, op) in case["ops"].as_array().unwrap().iter().enumerate() {
            let got = match op[0].as_str().unwrap() {
                "set" => {
                    let value = op[2].as_str().unwrap().to_string();
                    scripted
                        .borrow_mut()
                        .insert(op[1].as_str().unwrap().into(), value);
                    Value::Null
                }
                "set_live" => {
                    live.set(op[1].as_bool().unwrap());
                    Value::Null
                }
                "runs" => json!(runs.borrow()[op[1].as_str().unwrap()]),
                "liveness" => {
                    clock.set(op[1].as_u64().unwrap());
                    let r = checker.liveness();
                    json!({"status": r.status.as_str(), "http_status": r.http_status})
                }
                "readiness" => {
                    clock.set(op[1].as_u64().unwrap());
                    let r = checker.readiness();
                    let components: Map<String, Value> = r
                        .components
                        .iter()
                        .map(|(n, c)| (n.clone(), json!(c.status.as_str())))
                        .collect();
                    json!({"status": r.status.as_str(), "http_status": r.http_status, "components": components})
                }
                other => panic!("unknown op {other}"),
            };
            assert_eq!(got, case["expected"][i], "{}: op {i} {op}", name(case));
        }
    }
}
