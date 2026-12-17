//! Runnable demo of the API Composition lesson: one response is assembled
//! from the user, order and recommendation services; optional parts may fail.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_apicomposition
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::microservices::apicomposition::{
    ApiComposer, CallResult, Order, OrderDetailsComposer, OrderLine, User,
};

fn users(id: &str) -> CallResult<User> {
    match id {
        "u-1" => Ok(User {
            id: id.into(),
            name: "Ada".into(),
        }),
        _ => Err(format!("user {id} not found")),
    }
}

fn orders(id: &str) -> CallResult<Order> {
    Ok(Order {
        id: id.into(),
        user_id: "u-1".into(),
        items: vec![
            OrderLine {
                sku: "book".into(),
                quantity: 2,
                unit_price_cents: 1500,
            },
            OrderLine {
                sku: "pen".into(),
                quantity: 3,
                unit_price_cents: 250,
            },
        ],
    })
}

/// Composes order details with every service up, with the optional
/// recommendations down, and with the required user service failing; then
/// uses the generic `ApiComposer` directly.
fn main() {
    println!("== API Composition ==");

    let healthy = OrderDetailsComposer::new(
        Box::new(users),
        Box::new(orders),
        Box::new(|_: &str| -> CallResult<Vec<String>> { Ok(vec!["notebook".into()]) }),
    );
    match healthy.get_order_details("u-1", "o-1") {
        Ok(d) => println!(
            "all up -> order {} for {}, {} items, total {}, recommendations {:?}, errors {:?}",
            d.order_id, d.user_name, d.item_count, d.total_cents, d.recommendations, d.errors
        ),
        Err(e) => println!("all up -> error: {e}"),
    }

    // Recommendations are optional: their failure degrades the answer instead
    // of failing it.
    let degraded = OrderDetailsComposer::new(
        Box::new(users),
        Box::new(orders),
        Box::new(|_: &str| -> CallResult<Vec<String>> { Err("recommendations down".into()) }),
    );
    match degraded.get_order_details("u-1", "o-1") {
        Ok(d) => println!(
            "recommendations down -> total {}, recommendations {:?}, errors {:?}",
            d.total_cents, d.recommendations, d.errors
        ),
        Err(e) => println!("recommendations down -> error: {e}"),
    }

    // Error path: the user is required, so its failure fails the whole call.
    match healthy.get_order_details("u-404", "o-1") {
        Ok(d) => println!("unknown user -> unexpected {}", d.order_id),
        Err(e) => println!("unknown user -> error: {e}"),
    }

    // The generic composer: parts of different types, read back by type.
    let mut composer = ApiComposer::new();
    let _ = composer.add_part("price", true, || -> CallResult<u64> { Ok(4999) });
    let _ = composer.add_part("reviews", false, || -> CallResult<Vec<String>> {
        Err("reviews timed out".into())
    });
    // Edge case: two parts with the same name are a programming error.
    if let Err(e) = composer.add_part("price", true, || -> CallResult<u64> { Ok(1) }) {
        println!("add_part(\"price\") twice -> error: {e}");
    }
    match composer.compose() {
        Ok(mut c) => println!(
            "ApiComposer -> price {:?}, has reviews {}, errors {:?}",
            c.take::<u64>("price"),
            c.has("reviews"),
            c.errors
                .iter()
                .map(|f| format!("{}: {}", f.part, f.message))
                .collect::<Vec<_>>()
        ),
        Err(e) => println!("ApiComposer -> error: {e}"),
    }
}
