//! Factory method + decorator + strategy + builder in one small flow:
//!
//! 1. the decorator prices a customised drink,
//! 2. a strategy prices the whole order,
//! 3. the builder makes the payment request for the total,
//! 4. the factory picks the notifier for the receipt.
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;

use designpatterns::behavioral::strategy::{strategy_from_config, Checkout, RegularPricing};
use designpatterns::creational::builder::{HttpRequest, Method};
use designpatterns::creational::factorymethod::NotificationFactory;
use designpatterns::structural::decorator::order;

/// The flow under test. Returns the payment request and the receipt text.
fn checkout_coffee(
    base: &str,
    addons: &[&str],
    quantity: u64,
    checkout: &Checkout,
    channel: &str,
    customer: &str,
) -> Result<(HttpRequest, String), String> {
    let drink = order(base, addons).map_err(|e| e.to_string())?;
    let unit = u64::from(drink.cost_cents());
    let total = checkout.total(unit, quantity);

    let request = HttpRequest::builder()
        .method(Method::Post)
        .url("https://payments.example.test/charges")
        .header("Content-Type", "application/json")
        .query("idempotency_key", format!("{customer}-{total}"))
        .body(format!(
            r#"{{"customer":"{customer}","amount_cents":{total}}}"#
        ))
        .build()
        .map_err(|e| e.to_string())?;

    let notifier = NotificationFactory::new()
        .create(channel)
        .map_err(|e| e.to_string())?;
    let receipt = notifier.send(
        customer,
        &format!("{quantity} x {} = {total} cents", drink.description()),
    );
    Ok((request, receipt))
}

fn bulk() -> Checkout {
    let params: BTreeMap<String, u64> = [
        ("threshold".to_string(), 3),
        ("discount_cents".to_string(), 40),
    ]
    .into_iter()
    .collect();
    Checkout::new(strategy_from_config("bulk", &params).expect("valid config"))
}

#[test]
fn bulk_order_of_decorated_drinks() {
    // Espresso + Milk + Whip = 320 cents; bulk: (320 - 40) * 3 = 840.
    let (request, receipt) = checkout_coffee(
        "espresso",
        &["milk", "whip"],
        3,
        &bulk(),
        "email",
        "ann@example.test",
    )
    .unwrap();
    assert_eq!(request.method(), Method::Post);
    assert_eq!(
        request.body(),
        Some(r#"{"customer":"ann@example.test","amount_cents":840}"#)
    );
    assert_eq!(
        request.full_url(),
        "https://payments.example.test/charges?idempotency_key=ann@example.test-840"
    );
    assert_eq!(
        receipt,
        "[EMAIL] to=ann@example.test message=3 x Espresso, Milk, Whip = 840 cents"
    );
}

#[test]
fn below_threshold_pays_full_price_by_sms() {
    let (request, receipt) =
        checkout_coffee("house_blend", &["sugar"], 2, &bulk(), "sms", "+15550100").unwrap();
    assert!(request.body().unwrap().contains("\"amount_cents\":340"));
    assert_eq!(
        receipt,
        "[SMS] to=+15550100 message=2 x House Blend, Sugar = 340 cents"
    );
}

#[test]
fn swapping_strategy_changes_only_the_total() {
    let mut checkout = bulk();
    let (_, discounted) = checkout_coffee("espresso", &[], 5, &checkout, "push", "dev-1").unwrap();
    checkout.set_strategy(Box::new(RegularPricing));
    let (_, regular) = checkout_coffee("espresso", &[], 5, &checkout, "push", "dev-1").unwrap();
    assert!(discounted.ends_with("= 800 cents"));
    assert!(regular.ends_with("= 1000 cents"));
}

#[test]
fn errors_from_any_pattern_surface_as_err() {
    assert!(checkout_coffee("tea", &[], 1, &bulk(), "email", "a")
        .unwrap_err()
        .contains("tea"));
    assert!(checkout_coffee("espresso", &[], 1, &bulk(), "fax", "a")
        .unwrap_err()
        .contains("fax"));
}
