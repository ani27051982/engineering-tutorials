//! Fixture replays for the deployment patterns: `sidecar.json`,
//! `stranglerfig.json`, `bluegreen.json`, `canary.json` and
//! `featureflags.json`. Op scripts mix strings, numbers, lists and nulls, so
//! results are collected as `serde_json::Value` and compared with the
//! expected array in one assertion per case.
//!
//! Author: Animesh Kumar Dubey

use std::cell::{Cell, RefCell};
use std::rc::Rc;

use serde_json::{json, Value};

use crate::fixtures::{cases, load, name, str_of};
use designpatterns::microservices::apigateway::{Request, Response};
use designpatterns::microservices::bluegreen::BlueGreenDeployment;
use designpatterns::microservices::canary::{
    fnv1a32, stable_bucket, CanaryRelease, VersionMetrics, CANARY_STAGES,
};
use designpatterns::microservices::featureflags::{
    AttributeRule, EvaluationContext, FeatureFlags, FlagDefinition, Reason,
};
use designpatterns::microservices::sidecar::{Sidecar, SidecarConfig};
use designpatterns::microservices::stranglerfig::StranglerRouter;

const ERROR: &str = "error";

/// `null` for success, `"error"` for failure.
fn unit<E>(result: Result<(), E>) -> Value {
    result.map_or(json!(ERROR), |()| Value::Null)
}

/// The value for success, `"error"` for failure.
fn or_error<T: Into<Value>, E>(result: Result<T, E>) -> Value {
    result.map_or(json!(ERROR), Into::into)
}

fn arg(op: &Value, i: usize) -> &str {
    op[i].as_str().expect("string argument")
}

fn strings(v: &Value) -> Vec<String> {
    v.as_array()
        .expect("array")
        .iter()
        .map(|s| s.as_str().expect("string").to_string())
        .collect()
}

fn ops(case: &Value) -> &Vec<Value> {
    case["ops"].as_array().expect("ops array")
}

fn config(v: &Value) -> SidecarConfig {
    SidecarConfig::new(
        str_of(v, "auth_token"),
        v["retry_idempotent"].as_bool().unwrap(),
    )
}

#[test]
fn sidecar_fixture() {
    let fixture = load("sidecar");
    for case in cases(&fixture) {
        // The fake app answers the step's statuses in order (repeating the
        // last, 200 for none) and records (authorization, request id).
        let script: Rc<RefCell<Vec<u16>>> = Rc::default();
        let seen: Rc<RefCell<Vec<(String, String)>>> = Rc::default();
        let app = {
            let (script, seen) = (Rc::clone(&script), Rc::clone(&seen));
            move |req: &Request| {
                let mut seen = seen.borrow_mut();
                seen.push((
                    req.header("authorization").unwrap_or("").to_string(),
                    req.header("x-request-id").unwrap_or("").to_string(),
                ));
                let script = script.borrow();
                let status = script
                    .get(seen.len() - 1)
                    .or(script.last())
                    .copied()
                    .unwrap_or(200);
                Response::new(status, &format!("{} {}", req.method, req.path))
            }
        };
        let mut sidecar = Sidecar::new(app, config(&case["config"]));
        let mut results = Vec::new();
        for step in case["steps"].as_array().unwrap() {
            if str_of(step, "op") == "reconfigure" {
                sidecar.reconfigure(config(step));
                results.push(Value::Null);
                continue;
            }
            *script.borrow_mut() = step["app_statuses"]
                .as_array()
                .unwrap()
                .iter()
                .map(|s| s.as_u64().unwrap() as u16)
                .collect();
            seen.borrow_mut().clear();
            let mut req = Request::new(str_of(step, "method"), str_of(step, "path"));
            if !str_of(step, "request_id").is_empty() {
                req = req.with_header("x-request-id", str_of(step, "request_id"));
            }
            let res = sidecar.handle(&req);
            let seen = seen.borrow();
            let (auth, id) = seen.last().unwrap();
            assert_eq!(
                res.header("x-request-id"),
                Some(id.as_str()),
                "{}",
                name(case)
            );
            results.push(json!({"status": res.status, "attempts": seen.len(), "request_id": id, "auth_seen": auth}));
        }
        let metrics: Vec<Value> = sidecar
            .metrics()
            .into_iter()
            .map(|m| json!({"route": m.route, "count": m.count, "errors": m.errors}))
            .collect();
        let actual = json!({"results": results, "log": sidecar.log(), "metrics": metrics});
        assert_eq!(actual, case["expected"], "{}", name(case));
    }
}

#[test]
fn stranglerfig_fixture() {
    let fixture = load("stranglerfig");
    for case in cases(&fixture) {
        let differs = strings(&case["modern_differs"]);
        let fails = strings(&case["modern_fails"]);
        let modern_calls = Rc::new(Cell::new(0u64));
        let calls = Rc::clone(&modern_calls);
        let mut router = StranglerRouter::new(
            |r: &Request| Response::new(200, &format!("ok:{}", r.path)),
            move |r: &Request| {
                calls.set(calls.get() + 1);
                if fails.contains(&r.path) {
                    Response::new(500, "boom")
                } else if differs.contains(&r.path) {
                    Response::new(200, &format!("ok:{}:v2", r.path))
                } else {
                    Response::new(200, &format!("ok:{}", r.path))
                }
            },
        );
        let actual: Vec<Value> = ops(case)
            .iter()
            .map(|op| match arg(op, 0) {
                "shadow" => unit(router.shadow(arg(op, 1))),
                "migrate" => unit(router.migrate(arg(op, 1))),
                "rollback" => unit(router.rollback(arg(op, 1))),
                "route" => json!(router.route(arg(op, 1))),
                "handle" => {
                    let res = router.handle(&Request::new(arg(op, 1), arg(op, 2)));
                    json!(format!("{}:{}", res.status, res.body))
                }
                "mismatches" => json!(router.mismatches()),
                "routes" => json!(router.routes()),
                "modern_calls" => json!(modern_calls.get()),
                other => panic!("unknown op {other}"),
            })
            .collect();
        assert_eq!(Value::from(actual), case["expected"], "{}", name(case));
    }
}

#[test]
fn bluegreen_fixture() {
    let fixture = load("bluegreen");
    for case in cases(&fixture) {
        let unhealthy = strings(&case["unhealthy"]);
        let handler_for = |version: &str| {
            let version = version.to_string();
            let sick = unhealthy.contains(&version);
            move |r: &Request| match (r.path.as_str(), sick) {
                ("/health", true) => Response::new(503, "unhealthy"),
                ("/health", false) => Response::new(200, "ok"),
                _ => Response::new(200, &version),
            }
        };
        let initial = str_of(case, "initial_version");
        let mut bg = BlueGreenDeployment::new(initial, handler_for(initial));
        let actual: Vec<Value> = ops(case)
            .iter()
            .map(|op| match arg(op, 0) {
                "deploy" => or_error(bg.deploy(arg(op, 1), handler_for(arg(op, 1)))),
                "begin_switch" => or_error(bg.begin_switch()),
                "complete_switch" => or_error(bg.complete_switch()),
                "switch_over" => or_error(bg.switch_over()),
                "rollback" => or_error(bg.rollback()),
                "abort_switch" => unit(bg.abort_switch()),
                "live" => json!(bg.live()),
                "version" => or_error(bg.version_of(arg(op, 1))),
                "is_switching" => json!(bg.is_switching()),
                "serve" => json!(bg.handle(&Request::new("GET", arg(op, 1))).body),
                other => panic!("unknown op {other}"),
            })
            .collect();
        assert_eq!(Value::from(actual), case["expected"], "{}", name(case));
    }
}

fn pair(m: VersionMetrics) -> Value {
    json!([m.requests, m.errors])
}

#[test]
fn canary_fixture() {
    let fixture = load("canary");
    assert_eq!(json!(CANARY_STAGES), fixture["stages"]);
    for h in fixture["hashes"].as_array().unwrap() {
        let key = str_of(h, "key");
        assert_eq!(
            u64::from(fnv1a32(key)),
            h["fnv1a32"].as_u64().unwrap(),
            "{key}"
        );
        assert_eq!(
            u64::from(stable_bucket(key)),
            h["bucket"].as_u64().unwrap(),
            "{key}"
        );
    }
    for case in cases(&fixture) {
        let canary_status = case["canary_status"].as_u64().unwrap() as u16;
        let mut release = CanaryRelease::new(
            |_: &Request| Response::new(200, "stable"),
            move |_: &Request| Response::new(canary_status, "canary"),
            case["config"]["threshold_per_mille"].as_u64().unwrap() as u32,
            case["config"]["min_requests"].as_u64().unwrap() as u32,
        )
        .unwrap();
        let actual: Vec<Value> = ops(case)
            .iter()
            .map(|op| match arg(op, 0) {
                "promote" => or_error(release.promote()),
                "rollback" => unit(release.rollback()),
                "record" => unit(release.record(arg(op, 1), op[2].as_bool().unwrap())),
                "percent" => json!(release.percent()),
                "state" => json!(release.state().as_str()),
                "route" => json!(release.route(arg(op, 1))),
                "bucket" => json!(stable_bucket(arg(op, 1))),
                "serve" => {
                    let res = release.serve(arg(op, 1), &Request::new("GET", "/"));
                    json!(format!("{}:{}", res.body, res.status))
                }
                "metrics" => release.metrics(arg(op, 1)).map_or(json!(ERROR), pair),
                "stage_metrics" => pair(release.stage_metrics()),
                other => panic!("unknown op {other}"),
            })
            .collect();
        assert_eq!(Value::from(actual), case["expected"], "{}", name(case));
    }
}

fn definition(v: &Value) -> FlagDefinition {
    FlagDefinition {
        name: str_of(v, "name").to_string(),
        enabled: v["enabled"].as_bool().unwrap(),
        default_value: v["default_value"].as_bool().unwrap(),
        allowlist: strings(&v["allowlist"]),
        denylist: strings(&v["denylist"]),
        rules: v["rules"]
            .as_array()
            .unwrap()
            .iter()
            .map(|r| {
                AttributeRule::new(
                    str_of(r, "attribute"),
                    str_of(r, "equals"),
                    r["value"].as_bool().unwrap(),
                )
            })
            .collect(),
        rollout_percent: v["rollout_percent"].as_i64().unwrap() as i32,
    }
}

#[test]
fn featureflags_fixture() {
    let fixture = load("featureflags");
    let reasons: Vec<&str> = Reason::ALL.iter().map(|r| r.as_str()).collect();
    assert_eq!(json!(reasons), fixture["reasons"]);
    for b in fixture["buckets"].as_array().unwrap() {
        let key = str_of(b, "key");
        assert_eq!(key, format!("{}:{}", str_of(b, "flag"), str_of(b, "user")));
        assert_eq!(u64::from(fnv1a32(key)), b["fnv1a32"].as_u64().unwrap());
        assert_eq!(u64::from(stable_bucket(key)), b["bucket"].as_u64().unwrap());
    }
    for case in cases(&fixture) {
        let mut flags = FeatureFlags::new();
        for f in case["flags"].as_array().unwrap() {
            flags.define(definition(f)).unwrap();
        }
        let actual: Vec<Value> = ops(case)
            .iter()
            .map(|op| match arg(op, 0) {
                "evaluate" => {
                    let mut ctx = EvaluationContext::new(arg(op, 2));
                    for (k, v) in op[3].as_object().unwrap() {
                        ctx = ctx.with_attribute(k, v.as_str().unwrap());
                    }
                    let e = flags.evaluate(arg(op, 1), &ctx, op[4].as_bool().unwrap());
                    json!({"value": e.value, "reason": e.reason.as_str()})
                }
                "kill" => unit(flags.kill(arg(op, 1))),
                "enable" => unit(flags.enable(arg(op, 1))),
                "set_rollout" => {
                    unit(flags.set_rollout(arg(op, 1), op[2].as_i64().unwrap() as i32))
                }
                "define" => unit(flags.define(definition(&op[1]))),
                other => panic!("unknown op {other}"),
            })
            .collect();
        assert_eq!(Value::from(actual), case["expected"], "{}", name(case));
    }
}
