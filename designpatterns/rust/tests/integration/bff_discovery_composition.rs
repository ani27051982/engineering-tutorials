//! API gateway → mobile BFF → service discovery + API composition → pub/sub.
//!
//! The mobile BFF answers `GET /mobile/orders/{id}` for the user in
//! `x-user-id`. Each downstream call first asks a [`DiscoveryClient`] for an
//! instance (round robin), the [`OrderDetailsComposer`] joins the three
//! answers, and `order.viewed` is published to a [`PubSubBroker`], where an
//! analytics subscription on `order.*` polls and acknowledges it. In-process
//! only: the standard library has no HTTP server (see `main.rs`).
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::collections::BTreeMap;
use std::rc::Rc;

use designpatterns::microservices::apicomposition::{
    CallResult, Order, OrderDetailsComposer, OrderLine, User,
};
use designpatterns::microservices::apigateway::{ApiGateway, Request, Response};
use designpatterns::microservices::backendforfrontend::{CatalogService, MobileBff, Product};
use designpatterns::microservices::circuitbreaker::ManualClock;
use designpatterns::microservices::pubsub::PubSubBroker;
use designpatterns::microservices::servicediscovery::{DiscoveryClient, ServiceRegistry};

type Shared<T> = Rc<RefCell<T>>;

struct Stack {
    gateway: ApiGateway,
    clock: ManualClock,
    registry: Shared<ServiceRegistry<ManualClock>>,
    broker: Shared<PubSubBroker<ManualClock>>,
    /// Stands in for the network: address -> calls received.
    calls: Shared<BTreeMap<String, u32>>,
}

/// Picks an instance through discovery and "sends" the call to it; a failed
/// lookup (no healthy instance) is a failed call.
fn hit(
    discovery: &Shared<DiscoveryClient<ManualClock>>,
    calls: &Shared<BTreeMap<String, u32>>,
    service: &str,
) -> CallResult<()> {
    let instance = discovery
        .borrow_mut()
        .next_instance(service)
        .map_err(|e| e.to_string())?;
    *calls.borrow_mut().entry(instance.address).or_insert(0) += 1;
    Ok(())
}

fn stack() -> Stack {
    let clock = ManualClock::new(0);
    let registry = Rc::new(RefCell::new(
        ServiceRegistry::new(10_000, clock.clone()).unwrap(),
    ));
    for (service, id, address) in [
        ("users", "users-a", "10.0.1.1:80"),
        ("users", "users-b", "10.0.1.2:80"),
        ("orders", "orders-a", "10.0.2.1:80"),
        ("recommendations", "recs-a", "10.0.3.1:80"),
    ] {
        registry
            .borrow_mut()
            .register(service, id, address)
            .unwrap();
    }
    let discovery = Rc::new(RefCell::new(DiscoveryClient::new(Rc::clone(&registry))));
    let broker = Rc::new(RefCell::new(
        PubSubBroker::new(5_000, clock.clone()).unwrap(),
    ));
    broker
        .borrow_mut()
        .subscribe("analytics", "order.*")
        .unwrap();
    let calls: Shared<BTreeMap<String, u32>> = Rc::default();

    let (d, c) = (Rc::clone(&discovery), Rc::clone(&calls));
    let users = move |id: &str| -> CallResult<User> {
        hit(&d, &c, "users")?;
        Ok(User {
            id: id.into(),
            name: "Ada".into(),
        })
    };
    let (d, c) = (Rc::clone(&discovery), Rc::clone(&calls));
    let orders = move |id: &str| -> CallResult<Order> {
        hit(&d, &c, "orders")?;
        if id != "o-1" {
            return Err(format!("no order {id}"));
        }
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
                    quantity: 1,
                    unit_price_cents: 250,
                },
            ],
        })
    };
    let (d, c) = (Rc::clone(&discovery), Rc::clone(&calls));
    let recs = move |_: &str| -> CallResult<Vec<String>> {
        hit(&d, &c, "recommendations")?;
        Ok(vec!["lamp".into(), "desk".into()])
    };
    let composer = OrderDetailsComposer::new(Box::new(users), Box::new(orders), Box::new(recs));
    let mobile = MobileBff::new(
        Rc::new(CatalogService::new(vec![Product {
            id: "p1".into(),
            name: "Trail Shoe".into(),
            description: "Light".into(),
            price_cents: 8999,
            image_url: "https://img/p1.jpg".into(),
            category: "shoes".into(),
            stock: 3,
            weight_grams: 640,
        }])),
        MobileBff::DEFAULT_PAGE_SIZE,
    )
    .unwrap();

    let mut gateway = ApiGateway::new();
    gateway.route("/mobile", "mobile-bff");
    let events = Rc::clone(&broker);
    gateway.register("mobile-bff", move |request: &Request| {
        let parts: Vec<&str> = request.path.trim_start_matches('/').split('/').collect();
        if parts == ["mobile", "products"] {
            let page = mobile.product_list(1).unwrap();
            let body: String = page
                .items
                .iter()
                .map(|c| format!("{}:{}", c.id, c.thumbnail_url))
                .collect();
            return Response::new(200, &body);
        }
        let user_id = request.header("x-user-id").unwrap_or("");
        match composer.get_order_details(user_id, parts[2]) {
            // A required downstream failed: the BFF answers 502 itself.
            Err(e) => Response::new(502, &format!("cannot build order details: {}", e.part())),
            Ok(d) => {
                events
                    .borrow_mut()
                    .publish("order.viewed", &format!("{}:{user_id}", d.order_id))
                    .unwrap();
                let recs = d
                    .recommendations
                    .map_or_else(|| "-".to_string(), |r| r.join(","));
                Response::new(
                    200,
                    &format!(
                        "order={} user={} total_cents={} items={} recommendations={recs} errors={}",
                        d.order_id,
                        d.user_name,
                        d.total_cents,
                        d.item_count,
                        d.errors.join(",")
                    ),
                )
            }
        }
    });
    Stack {
        gateway,
        clock,
        registry,
        broker,
        calls,
    }
}

impl Stack {
    fn get(&mut self, path: &str) -> Response {
        self.gateway
            .handle(Request::new("GET", path).with_header("X-User-Id", "u-1"))
    }
}

const FULL_BODY: &str =
    "order=o-1 user=Ada total_cents=3250 items=3 recommendations=lamp,desk errors=";

#[test]
fn composed_order_details_through_the_gateway() {
    let mut s = stack();
    let response = s.get("/mobile/orders/o-1");
    assert_eq!((response.status, response.body.as_str()), (200, FULL_BODY));
    assert_eq!(response.header("x-request-id"), Some("req-1"));
}

#[test]
fn discovery_spreads_user_calls_over_both_instances() {
    let mut s = stack();
    s.get("/mobile/orders/o-1");
    s.get("/mobile/orders/o-1");
    let calls = s.calls.borrow();
    assert_eq!(calls["10.0.1.1:80"], 1);
    assert_eq!(calls["10.0.1.2:80"], 1);
    assert_eq!(calls["10.0.2.1:80"], 2);
}

#[test]
fn order_viewed_event_reaches_analytics_once_acknowledged() {
    let mut s = stack();
    s.get("/mobile/orders/o-1");
    let mut broker = s.broker.borrow_mut();
    let messages = broker.poll("analytics", 10).unwrap();
    assert_eq!(messages.len(), 1);
    assert_eq!(messages[0].topic, "order.viewed");
    assert_eq!(messages[0].payload, "o-1:u-1");
    assert!(broker.ack("analytics", &messages[0].id).unwrap());
    assert_eq!(broker.pending_count("analytics").unwrap(), 0);
}

#[test]
fn expired_recommendations_instance_gives_a_partial_response() {
    let mut s = stack();
    s.clock.set(6_000);
    for (service, id) in [
        ("users", "users-a"),
        ("users", "users-b"),
        ("orders", "orders-a"),
    ] {
        s.registry.borrow_mut().heartbeat(service, id).unwrap();
    }
    s.clock.set(10_000); // recs-a missed its heartbeat and expired
    let response = s.get("/mobile/orders/o-1");
    assert_eq!(response.status, 200);
    assert!(
        response
            .body
            .ends_with("recommendations=- errors=recommendations"),
        "{}",
        response.body
    );
}

#[test]
fn missing_order_is_a_bad_gateway_and_publishes_nothing() {
    let mut s = stack();
    let response = s.get("/mobile/orders/o-404");
    assert_eq!(
        (response.status, response.body.as_str()),
        (502, "cannot build order details: order")
    );
    assert_eq!(s.broker.borrow().pending_count("analytics").unwrap(), 0);
}

#[test]
fn mobile_product_list_is_served_by_the_same_bff() {
    let mut s = stack();
    assert_eq!(
        s.get("/mobile/products").body,
        "p1:https://img/p1.jpg?w=200"
    );
}
