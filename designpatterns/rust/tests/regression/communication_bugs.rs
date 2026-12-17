//! Named regression tests for the microservices communication lessons: one
//! per bug that is easy to reintroduce. The test name is the bug; the comment
//! says how it would creep back in.
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::rc::Rc;

use designpatterns::microservices::apicomposition::{ApiComposer, CompositionError};
use designpatterns::microservices::backendforfrontend::{CatalogService, MobileBff, Product};
use designpatterns::microservices::circuitbreaker::ManualClock;
use designpatterns::microservices::pubsub::{topic_matches, PubSubBroker};
use designpatterns::microservices::servicediscovery::{
    DiscoveryClient, DiscoveryError, ServiceRegistry,
};

/// Bug: keeping a stored index into the instance list instead of taking the
/// counter modulo the *current* healthy list; after an instance expires the
/// index points past the end (a panic) or at a dead instance.
#[test]
fn round_robin_index_stays_in_range_after_an_instance_expires() {
    let clock = ManualClock::new(0);
    let registry = Rc::new(RefCell::new(
        ServiceRegistry::new(1_000, clock.clone()).unwrap(),
    ));
    for id in ["a", "b", "c"] {
        registry
            .borrow_mut()
            .register("orders", id, &format!("addr-{id}"))
            .unwrap();
    }
    let mut client = DiscoveryClient::new(Rc::clone(&registry));
    client.next_instance("orders").unwrap();
    client.next_instance("orders").unwrap(); // counter 2: would pick "c" next
    clock.set(600);
    registry.borrow_mut().heartbeat("orders", "a").unwrap();
    clock.set(1_000); // b and c expire
    for _ in 0..3 {
        assert_eq!(client.next_instance("orders").unwrap().address, "addr-a");
    }
}

/// Bug: a heartbeat that arrives after the TTL refreshes the timestamp and
/// quietly revives an instance that clients were already told was gone.
#[test]
fn heartbeat_does_not_revive_an_expired_instance() {
    let clock = ManualClock::new(0);
    let mut registry = ServiceRegistry::new(1_000, clock.clone()).unwrap();
    registry.register("users", "u-1", "10.0.0.1:80").unwrap();
    clock.set(1_000);
    assert!(matches!(
        registry.heartbeat("users", "u-1"),
        Err(DiscoveryError::UnknownInstance(_))
    ));
    assert!(matches!(
        registry.healthy_instances("users"),
        Err(DiscoveryError::UnknownService(_))
    ));
}

/// Bug: a sequential composer that returns at the first failure (`?` inside
/// the loop) never calls the later parts, which a parallel fan-out would have
/// called, so behaviour changes the day the calls are parallelised.
#[test]
fn composer_calls_later_parts_after_an_earlier_part_fails() {
    let called = RefCell::new(Vec::new());
    let mut composer = ApiComposer::new();
    composer
        .add_part("user", true, || {
            called.borrow_mut().push("user");
            Err::<u8, _>("down".to_string())
        })
        .unwrap()
        .add_part("order", true, || {
            called.borrow_mut().push("order");
            Ok(1u8)
        })
        .unwrap()
        .add_part("recommendations", false, || {
            called.borrow_mut().push("recommendations");
            Err::<u8, _>("down".to_string())
        })
        .unwrap();
    let err = composer.compose().unwrap_err();
    assert!(matches!(err, CompositionError::RequiredPartFailed { ref part, .. } if part == "user"));
    assert_eq!(*called.borrow(), ["user", "order", "recommendations"]);
}

/// Bug: deciding "more pages follow" with `items.len() == page_size` offers a
/// next page when the last page is exactly full, so the app fetches an empty
/// page.
#[test]
fn mobile_next_page_is_none_when_the_last_page_is_exactly_full() {
    let products = (1..=4)
        .map(|i| Product {
            id: format!("p{i}"),
            name: format!("n{i}"),
            description: String::new(),
            price_cents: 100,
            image_url: format!("i{i}"),
            category: "c".into(),
            stock: 1,
            weight_grams: 1,
        })
        .collect();
    let mobile = MobileBff::new(Rc::new(CatalogService::new(products)), 2).unwrap();
    let page = mobile.product_list(2).unwrap();
    assert_eq!(page.items.len(), 2);
    assert_eq!(page.next_page, None);
}

/// Bug: one queue shared by every subscription, so an ack by one consumer
/// removes the message for the others (competing consumers, not fan-out).
#[test]
fn ack_in_one_subscription_does_not_remove_the_other_copy() {
    let mut broker = PubSubBroker::new(1_000, ManualClock::new(0)).unwrap();
    broker.subscribe("billing", "orders.created").unwrap();
    broker.subscribe("email", "orders.created").unwrap();
    let id = broker.publish("orders.created", "o-1").unwrap();
    broker.poll("billing", 1).unwrap();
    assert!(broker.ack("billing", &id).unwrap());
    let email = broker.poll("email", 1).unwrap();
    assert_eq!(email.len(), 1);
    assert_eq!(email[0].id, id);
}

/// Bug: matching `orders.*` with a string prefix (`starts_with("orders.")`)
/// also matches `orders.created.eu`.
#[test]
fn wildcard_does_not_match_extra_segments() {
    assert!(!topic_matches("orders.*", "orders.created.eu"));
    assert!(!topic_matches("orders.*", "orders"));
    assert!(topic_matches("orders.*", "orders.created"));
}
