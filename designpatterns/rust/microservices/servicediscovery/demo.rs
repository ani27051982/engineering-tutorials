//! Runnable demo of the Service Discovery lesson: instances register with a
//! TTL and heartbeats, and a client round-robins over the healthy ones.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_servicediscovery
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::rc::Rc;

use designpatterns::microservices::servicediscovery::{
    DiscoveryClient, ManualClock, ServiceRegistry,
};

/// Registers two instances, balances across them, lets one expire, evicts it,
/// and shows the errors for unknown services and an empty pool.
fn main() {
    println!("== Service Discovery ==");

    // An injected clock makes expiry deterministic: no real waiting.
    let clock = ManualClock::new(0);
    let registry = match ServiceRegistry::new(10_000, clock.clone()) {
        Ok(r) => Rc::new(RefCell::new(r)),
        Err(e) => {
            println!("ServiceRegistry::new -> error: {e}");
            return;
        }
    };
    let _ = registry
        .borrow_mut()
        .register("orders", "o-1", "10.0.0.1:8080");
    let _ = registry
        .borrow_mut()
        .register("orders", "o-2", "10.0.0.2:8080");
    println!("register orders o-1 10.0.0.1, o-2 10.0.0.2 (ttl 10000 ms)");

    let mut client = DiscoveryClient::new(Rc::clone(&registry));
    for _ in 0..3 {
        match client.next_instance("orders") {
            Ok(i) => println!("next_instance(orders) -> {} {}", i.instance_id, i.address),
            Err(e) => println!("next_instance(orders) -> error: {e}"),
        }
    }

    // Only o-2 sends a heartbeat; o-1 goes silent and expires.
    clock.advance(6_000);
    let _ = registry.borrow_mut().heartbeat("orders", "o-2");
    clock.advance(6_000);
    println!("t=12000, only o-2 heartbeated at t=6000");
    let healthy = registry.borrow().healthy_instances("orders");
    println!(
        "healthy_instances(orders) -> {:?}",
        healthy.map(|v| v.into_iter().map(|i| i.instance_id).collect::<Vec<_>>())
    );
    println!(
        "evict_expired() -> {} removed",
        registry.borrow_mut().evict_expired()
    );
    // A heartbeat can't bring an evicted instance back: it must re-register.
    println!(
        "heartbeat(orders, o-1) -> {:?}",
        registry
            .borrow_mut()
            .heartbeat("orders", "o-1")
            .map_err(|e| e.to_string())
    );

    println!(
        "deregister(orders, o-2) -> {}",
        registry.borrow_mut().deregister("orders", "o-2")
    );
    match client.next_instance("orders") {
        Ok(i) => println!("next_instance(orders) -> unexpected {}", i.instance_id),
        Err(e) => println!("next_instance(orders) with none left -> error: {e}"),
    }
    match client.next_instance("billing") {
        Ok(i) => println!("next_instance(billing) -> unexpected {}", i.instance_id),
        Err(e) => println!("next_instance(billing) -> error: {e}"),
    }
    println!(
        "ServiceRegistry::new(ttl 0) -> {:?}",
        ServiceRegistry::new(0, clock.clone())
            .map(|_| ())
            .map_err(|e| e.to_string())
    );
}
