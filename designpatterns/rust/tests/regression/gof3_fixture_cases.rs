//! Fixture cases for Template Method, Visitor and Interpreter
//! (`templatemethod.json`, `visitor.json`, `interpreter.json`).
//!
//! Author: Animesh Kumar Dubey

use std::collections::HashMap;

use serde_json::{json, Value};

use crate::fixtures::{cases, load, name, str_of};
use designpatterns::behavioral::interpreter::{parse, InterpreterError};
use designpatterns::behavioral::templatemethod::create_exporter;
use designpatterns::behavioral::visitor::{
    create_item, ShippingVisitor, ShoppingCart, TaxVisitor, WeightVisitor, TAX_PERCENT,
};

fn is_error(v: &Value) -> bool {
    v.as_str() == Some("error")
}

fn strings(v: &Value) -> Vec<String> {
    v.as_array()
        .expect("array")
        .iter()
        .map(|s| s.as_str().expect("string").to_string())
        .collect()
}

#[test]
fn templatemethod_fixture() {
    let fx = load("templatemethod");
    for case in cases(&fx) {
        let columns = strings(&case["columns"]);
        let column_refs: Vec<&str> = columns.iter().map(String::as_str).collect();
        let rows: Vec<Vec<String>> = case["rows"]
            .as_array()
            .unwrap()
            .iter()
            .map(strings)
            .collect();
        let got = create_exporter(str_of(case, "format"), &column_refs)
            .and_then(|e| e.export(&rows))
            .map(|r| json!({"lines": r.lines, "steps": r.steps}));
        let expected = &case["expected"];
        if is_error(expected) {
            assert!(
                got.is_err(),
                "{}: expected an error, got {got:?}",
                name(case)
            );
        } else {
            assert_eq!(&got.unwrap(), expected, "{}", name(case));
        }
    }
}

#[test]
fn visitor_fixture() {
    let fx = load("visitor");
    let rates: HashMap<String, i64> = TAX_PERCENT
        .iter()
        .map(|(k, v)| (k.to_string(), *v))
        .collect();
    let fixture_rates: HashMap<String, i64> = fx["tax_percent"]
        .as_object()
        .unwrap()
        .iter()
        .map(|(k, v)| (k.clone(), v.as_i64().unwrap()))
        .collect();
    assert_eq!(rates, fixture_rates);
    for case in cases(&fx) {
        let mut cart = ShoppingCart::new();
        let built: Result<(), _> = case["items"].as_array().unwrap().iter().try_for_each(|it| {
            let item = create_item(
                str_of(it, "kind"),
                str_of(it, "name"),
                it["price_cents"].as_i64().unwrap(),
                it["weight_grams"].as_i64().unwrap(),
            )?;
            cart.add(item);
            Ok::<(), designpatterns::behavioral::visitor::VisitorError>(())
        });
        let expected = &case["expected"];
        if is_error(expected) {
            assert!(built.is_err(), "{}: expected an error", name(case));
            continue;
        }
        built.unwrap();
        let (mut tax, mut ship, mut weight) = (
            TaxVisitor::default(),
            ShippingVisitor::default(),
            WeightVisitor::default(),
        );
        cart.accept(&mut tax);
        cart.accept(&mut ship);
        cart.accept(&mut weight);
        let got = json!({
            "tax_cents": tax.per_item_cents(),
            "tax_total_cents": tax.total_cents(),
            "shipping_cents": ship.per_item_cents(),
            "shipping_total_cents": ship.total_cents(),
            "weight_total_grams": weight.total_grams(),
        });
        assert_eq!(&got, expected, "{}", name(case));
    }
}

#[test]
fn interpreter_fixture() {
    let fx = load("interpreter");
    for case in cases(&fx) {
        let ctx: HashMap<String, i64> = case["variables"]
            .as_object()
            .unwrap()
            .iter()
            .map(|(k, v)| (k.clone(), v.as_i64().unwrap()))
            .collect();
        let inputs = case["inputs"].as_array().unwrap();
        let expected = case["expected"].as_array().unwrap();
        for (input, want) in inputs.iter().zip(expected) {
            let source = input.as_str().unwrap();
            let parsed = parse(source);
            if is_error(want) {
                assert!(
                    matches!(parsed, Err(InterpreterError::Syntax(_))),
                    "{}: {source:?} should not parse, got {parsed:?}",
                    name(case)
                );
                continue;
            }
            let tree = parsed.unwrap_or_else(|e| panic!("{}: {source:?}: {e}", name(case)));
            assert_eq!(tree.to_string(), str_of(want, "canonical"), "{source:?}");
            // The canonical text parses back to the same tree.
            assert_eq!(parse(&tree.to_string()).as_ref(), Ok(&tree), "{source:?}");
            let value = tree.evaluate(&ctx);
            if is_error(&want["value"]) {
                assert!(
                    value.is_err(),
                    "{source:?}: expected an error, got {value:?}"
                );
            } else {
                assert_eq!(value, Ok(want["value"].as_i64().unwrap()), "{source:?}");
            }
        }
    }
}
