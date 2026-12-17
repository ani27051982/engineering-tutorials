//! Every case of every design-pattern fixture file, one test per file.
//! Assertion messages name the fixture case so a failure points at it.
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;

use serde_json::{json, Value};

use crate::fixtures::{cases, load, name, str_of, u64_of};
use designpatterns::behavioral::command::TextEditor;
use designpatterns::behavioral::observer::EventBus;
use designpatterns::behavioral::state::Order;
use designpatterns::behavioral::strategy::strategy_from_config;
use designpatterns::microservices::apigateway::{ApiGateway, Request, Response, RouteTable};
use designpatterns::microservices::circuitbreaker::{CircuitBreaker, CircuitError, ManualClock};
use designpatterns::microservices::retry::{RecordingSleeper, RetryPolicy};
use designpatterns::microservices::saga::Saga;
use designpatterns::structural::decorator::{
    order, ESPRESSO_CENTS, HOUSE_BLEND_CENTS, MILK_CENTS, SUGAR_CENTS, WHIP_CENTS,
};

#[test]
fn decorator_fixture() {
    let fixture = load("decorator");
    // The menu is in the file too; if the shared menu ever changes, this
    // fails first with a clear message instead of every case failing.
    let menu = &fixture["menu"];
    assert_eq!(
        menu["bases"],
        json!({"espresso": ESPRESSO_CENTS, "house_blend": HOUSE_BLEND_CENTS})
    );
    assert_eq!(
        menu["addons"],
        json!({"milk": MILK_CENTS, "sugar": SUGAR_CENTS, "whip": WHIP_CENTS})
    );

    for case in cases(&fixture) {
        let addons: Vec<&str> = case["addons"]
            .as_array()
            .unwrap()
            .iter()
            .map(|a| a.as_str().unwrap())
            .collect();
        let drink = order(str_of(case, "base"), &addons).expect("menu items");
        assert_eq!(
            u64::from(drink.cost_cents()),
            u64_of(case, "expected_cost"),
            "{case}"
        );
        assert_eq!(
            drink.description(),
            str_of(case, "expected_description"),
            "{case}"
        );
    }
}

#[test]
fn strategy_fixture() {
    let fixture = load("strategy");
    for case in cases(&fixture) {
        let params: BTreeMap<String, u64> = case["params"]
            .as_object()
            .unwrap()
            .iter()
            .map(|(k, v)| (k.clone(), v.as_u64().unwrap()))
            .collect();
        let strategy =
            strategy_from_config(str_of(case, "strategy"), &params).expect("valid strategy");
        let got = strategy.price_cents(u64_of(case, "unit_price_cents"), u64_of(case, "quantity"));
        assert_eq!(got, u64_of(case, "expected_cents"), "{case}");
    }
}

#[test]
fn observer_fixture() {
    let fixture = load("observer");
    for case in cases(&fixture) {
        let mut bus: EventBus = EventBus::new();
        let mut delivered = Vec::new();
        for op in case["ops"].as_array().unwrap() {
            let args: Vec<&str> = op
                .as_array()
                .unwrap()
                .iter()
                .map(|a| a.as_str().unwrap())
                .collect();
            match args[0] {
                "subscribe" => {
                    bus.subscribe(args[1], args[2]);
                }
                "unsubscribe" => {
                    bus.unsubscribe(args[1], args[2]);
                }
                "publish" => delivered.extend(bus.publish(args[1], &args[2].to_string())),
                other => panic!("unknown op {other}"),
            }
        }
        assert_eq!(json!(delivered), case["expected"], "case {:?}", name(case));
    }
}

#[test]
fn command_fixture() {
    let fixture = load("command");
    for case in cases(&fixture) {
        let mut editor = TextEditor::new();
        let mut texts = Vec::new();
        for op in case["ops"].as_array().unwrap() {
            match op[0].as_str().unwrap() {
                "append" => editor.append(op[1].as_str().unwrap()),
                "delete" => editor.delete(op[1].as_u64().unwrap() as usize),
                "undo" => {
                    editor.undo();
                }
                "redo" => {
                    editor.redo();
                }
                other => panic!("unknown op {other}"),
            }
            texts.push(editor.text().to_string());
        }
        assert_eq!(json!(texts), case["expected"], "case {:?}", name(case));
    }
}

#[test]
fn state_fixture() {
    let fixture = load("state");
    assert_eq!(fixture["initial_state"], "NEW");
    for case in cases(&fixture) {
        let mut order = Order::new();
        assert_eq!(order.status().as_str(), "NEW");
        let results: Vec<String> = case["events"]
            .as_array()
            .unwrap()
            .iter()
            .map(|e| match order.handle(e.as_str().unwrap()) {
                Ok(status) => status.as_str().to_string(),
                Err(_) => "error".to_string(),
            })
            .collect();
        assert_eq!(json!(results), case["expected"], "case {:?}", name(case));
    }
}

#[test]
fn circuitbreaker_fixture() {
    let fixture = load("circuitbreaker");
    for case in cases(&fixture) {
        let clock = ManualClock::new(0);
        let threshold = u32::try_from(u64_of(case, "failure_threshold")).unwrap();
        let mut breaker =
            CircuitBreaker::new(threshold, u64_of(case, "reset_timeout_ms"), clock.clone());
        let mut results = Vec::new();
        for step in case["steps"].as_array().unwrap() {
            clock.set(u64_of(step, "t"));
            let succeed = str_of(step, "outcome") == "success";
            let result = match breaker.call(|| if succeed { Ok(()) } else { Err(()) }) {
                Ok(()) => "ok",
                Err(CircuitError::Inner(())) => "error",
                Err(CircuitError::Open) => "rejected",
            };
            results.push(json!({"result": result, "state": breaker.state().as_str()}));
        }
        assert_eq!(
            Value::Array(results),
            case["expected"],
            "case {:?}",
            name(case)
        );
    }
}

#[test]
fn retry_fixture() {
    let fixture = load("retry");
    for case in cases(&fixture) {
        let cfg = &case["config"];
        let policy = RetryPolicy::new(
            u32::try_from(u64_of(cfg, "max_attempts")).unwrap(),
            u64_of(cfg, "base_delay_ms"),
            u64_of(cfg, "multiplier"),
            u64_of(cfg, "max_delay_ms"),
        )
        .expect("valid config");
        let outcomes: Vec<&str> = case["outcomes"]
            .as_array()
            .unwrap()
            .iter()
            .map(|o| o.as_str().unwrap())
            .collect();
        let mut sleeper = RecordingSleeper::new();
        let mut attempts = 0;
        let result = policy.execute(&mut sleeper, |attempt| {
            attempts = attempt;
            // Outcomes past the end of the list count as failures, as in the reference.
            match outcomes.get(attempt as usize - 1) {
                Some(&"ok") => Ok(()),
                _ => Err(()),
            }
        });
        let got = json!({
            "result": if result.is_ok() { "ok" } else { "error" },
            "attempts": attempts,
            "delays_ms": sleeper.delays,
        });
        assert_eq!(got, case["expected"], "case {:?}", name(case));
    }
}

#[test]
fn saga_fixture() {
    let fixture = load("saga");
    for case in cases(&fixture) {
        let mut saga = Saga::new();
        for step in case["steps"].as_array().unwrap() {
            let fails = step["fail"].as_bool().unwrap();
            saga = saga.step(
                str_of(step, "name"),
                move || {
                    if fails {
                        Err("injected".to_string())
                    } else {
                        Ok(())
                    }
                },
                || {},
            );
        }
        let outcome = saga.run();
        let got = json!({"status": outcome.status.as_str(), "log": outcome.log});
        assert_eq!(got, case["expected"], "case {:?}", name(case));
    }
}

#[test]
fn apigateway_fixture() {
    let fixture = load("apigateway");
    for case in cases(&fixture) {
        let routes: Vec<(&str, &str)> = case["routes"]
            .as_array()
            .unwrap()
            .iter()
            .map(|r| (r[0].as_str().unwrap(), r[1].as_str().unwrap()))
            .collect();

        // 1. The route table alone.
        let mut table = RouteTable::new();
        // 2. The same routes through a full gateway whose services echo their name.
        let mut gateway = ApiGateway::new();
        for &(prefix, service) in &routes {
            table.add(prefix, service);
            gateway.route(prefix, service);
            let svc = service.to_string();
            gateway.register(service, move |_: &Request| Response::new(200, &svc));
        }

        for request in case["requests"].as_array().unwrap() {
            let path = str_of(request, "path");
            let expected = str_of(request, "expected");
            assert_eq!(
                table.resolve(path).unwrap_or("404"),
                expected,
                "{} {path}",
                name(case)
            );

            let res = gateway.handle(Request::new("GET", path));
            let got = if res.status == 404 {
                "404".to_string()
            } else {
                res.body
            };
            assert_eq!(got, expected, "gateway: {} {path}", name(case));
        }
    }
}
