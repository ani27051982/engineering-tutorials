//! Every case of the microservices communication fixtures
//! (`servicediscovery`, `apicomposition`, `backendforfrontend`, `pubsub`).
//! Results are turned into `serde_json::Value`s with the fixture's snake_case
//! field names and compared with `expected`; `"error"` means "returned Err".
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::collections::BTreeSet;
use std::rc::Rc;

use serde_json::{json, Value};

use crate::fixtures::{cases, load, name, str_of, u64_of};
use designpatterns::microservices::apicomposition::{
    CallResult, Order, OrderDetailsComposer, OrderLine, User,
};
use designpatterns::microservices::backendforfrontend::{
    CatalogService, MobileBff, MobileProductDetail, MobileProductPage, Product, WebBff,
    WebProductDetail, WebProductPage, WebProductView,
};
use designpatterns::microservices::circuitbreaker::ManualClock;
use designpatterns::microservices::pubsub::{Message, PubSubBroker};
use designpatterns::microservices::servicediscovery::{DiscoveryClient, ServiceRegistry};

const ERROR: &str = "error";

/// `Ok(v)` becomes `v`, any `Err` becomes the fixture's `"error"` marker.
fn or_error<T, E>(result: Result<T, E>, to_json: impl FnOnce(T) -> Value) -> Value {
    result.map(to_json).unwrap_or_else(|_| json!(ERROR))
}

fn arg_str(op: &Value, i: usize) -> &str {
    op[i].as_str().expect("string argument")
}

fn arg_u64(op: &Value, i: usize) -> u64 {
    op[i].as_u64().expect("integer argument")
}

#[test]
fn servicediscovery_fixture() {
    let fixture = load("servicediscovery");
    for case in cases(&fixture) {
        let clock = ManualClock::new(0);
        let registry = Rc::new(RefCell::new(
            ServiceRegistry::new(u64_of(case, "ttl_ms"), clock.clone()).expect("valid ttl"),
        ));
        let mut client = DiscoveryClient::new(Rc::clone(&registry));
        let expected = case["expected"].as_array().unwrap();
        for (i, op) in case["ops"].as_array().unwrap().iter().enumerate() {
            let got = match arg_str(op, 0) {
                "advance" => {
                    clock.advance(arg_u64(op, 1));
                    Value::Null
                }
                "register" => or_error(
                    registry
                        .borrow_mut()
                        .register(arg_str(op, 1), arg_str(op, 2), arg_str(op, 3)),
                    |_| Value::Null,
                ),
                "heartbeat" => or_error(
                    registry
                        .borrow_mut()
                        .heartbeat(arg_str(op, 1), arg_str(op, 2)),
                    |_| Value::Null,
                ),
                "deregister" => json!(registry
                    .borrow_mut()
                    .deregister(arg_str(op, 1), arg_str(op, 2))),
                "evict_expired" => json!(registry.borrow_mut().evict_expired()),
                "healthy_instances" => {
                    or_error(registry.borrow().healthy_instances(arg_str(op, 1)), |v| {
                        json!(v.iter().map(|i| i.instance_id.clone()).collect::<Vec<_>>())
                    })
                }
                "next_instance" => {
                    or_error(client.next_instance(arg_str(op, 1)), |i| json!(i.address))
                }
                other => panic!("unknown op {other}"),
            };
            assert_eq!(got, expected[i], "{}: op {i} {op}", name(case));
        }
    }
}

#[test]
fn apicomposition_fixture() {
    let fixture = load("apicomposition");
    let downstream = Rc::new(fixture["downstream"].clone());
    for case in cases(&fixture) {
        let failing: Rc<BTreeSet<String>> = Rc::new(
            case["failing"]
                .as_array()
                .unwrap()
                .iter()
                .map(|f| f.as_str().unwrap().to_string())
                .collect(),
        );
        // Each downstream fails when it is listed in `failing` or the record
        // is missing, exactly like the reference.
        let (d, f) = (Rc::clone(&downstream), Rc::clone(&failing));
        let users = move |id: &str| -> CallResult<User> {
            match d["users"][id]["name"].as_str() {
                Some(n) if !f.contains("users") => Ok(User {
                    id: id.into(),
                    name: n.into(),
                }),
                _ => Err(format!("users: {id} unavailable")),
            }
        };
        let (d, f) = (Rc::clone(&downstream), Rc::clone(&failing));
        let orders = move |id: &str| -> CallResult<Order> {
            let o = &d["orders"][id];
            if f.contains("orders") || o.is_null() {
                return Err(format!("orders: {id} unavailable"));
            }
            let items = o["items"]
                .as_array()
                .unwrap()
                .iter()
                .map(|it| OrderLine {
                    sku: it[0].as_str().unwrap().into(),
                    quantity: u32::try_from(it[1].as_u64().unwrap()).unwrap(),
                    unit_price_cents: it[2].as_u64().unwrap(),
                })
                .collect();
            Ok(Order {
                id: id.into(),
                user_id: str_of(o, "user_id").into(),
                items,
            })
        };
        let (d, f) = (Rc::clone(&downstream), Rc::clone(&failing));
        let recs = move |id: &str| -> CallResult<Vec<String>> {
            match d["recommendations"][id].as_array() {
                Some(r) if !f.contains("recommendations") => {
                    Ok(r.iter().map(|s| s.as_str().unwrap().to_string()).collect())
                }
                _ => Err(format!("recommendations: {id} unavailable")),
            }
        };
        let composer = OrderDetailsComposer::new(Box::new(users), Box::new(orders), Box::new(recs));
        let got = or_error(
            composer.get_order_details(str_of(case, "user_id"), str_of(case, "order_id")),
            |d| {
                json!({
                    "order_id": d.order_id, "user_name": d.user_name,
                    "total_cents": d.total_cents, "item_count": d.item_count,
                    "recommendations": d.recommendations, "errors": d.errors,
                })
            },
        );
        assert_eq!(got, case["expected"], "{}", name(case));
    }
}

fn mobile_page(p: MobileProductPage) -> Value {
    let items: Vec<Value> = p
        .items
        .into_iter()
        .map(|c| json!({"id": c.id, "name": c.name, "price_cents": c.price_cents, "thumbnail_url": c.thumbnail_url}))
        .collect();
    json!({"items": items, "next_page": p.next_page})
}

fn mobile_detail(d: MobileProductDetail) -> Value {
    json!({"id": d.id, "name": d.name, "price_cents": d.price_cents,
           "thumbnail_url": d.thumbnail_url, "in_stock": d.in_stock})
}

fn web_view(v: WebProductView) -> Value {
    json!({"id": v.id, "name": v.name, "description": v.description, "price_cents": v.price_cents,
           "image_url": v.image_url, "category": v.category, "in_stock": v.in_stock})
}

fn web_page(p: WebProductPage) -> Value {
    let items: Vec<Value> = p.items.into_iter().map(web_view).collect();
    json!({"items": items, "page": p.page, "page_size": p.page_size,
           "total_items": p.total_items, "total_pages": p.total_pages})
}

fn web_detail(d: WebProductDetail) -> Value {
    let mut v = web_view(d.product);
    let related: Vec<Value> = d
        .related
        .into_iter()
        .map(|r| json!({"id": r.id, "name": r.name, "price_cents": r.price_cents}))
        .collect();
    v["related"] = json!(related);
    v
}

#[test]
fn backendforfrontend_fixture() {
    let fixture = load("backendforfrontend");
    let products = fixture["products"]
        .as_array()
        .unwrap()
        .iter()
        .map(|p| Product {
            id: str_of(p, "id").into(),
            name: str_of(p, "name").into(),
            description: str_of(p, "description").into(),
            price_cents: u64_of(p, "price_cents"),
            image_url: str_of(p, "image_url").into(),
            category: str_of(p, "category").into(),
            stock: u32::try_from(u64_of(p, "stock")).unwrap(),
            weight_grams: u32::try_from(u64_of(p, "weight_grams")).unwrap(),
        })
        .collect();
    let catalog = Rc::new(CatalogService::new(products));
    let size = |field: &str| usize::try_from(u64_of(&fixture, field)).unwrap();
    let mobile = MobileBff::new(Rc::clone(&catalog), size("mobile_page_size")).unwrap();
    let web = WebBff::new(catalog, size("web_page_size"), size("related_limit")).unwrap();
    for case in cases(&fixture) {
        for request in case["requests"].as_array().unwrap() {
            let arg = &request["arg"];
            let page = || usize::try_from(arg.as_u64().unwrap()).unwrap();
            let got = match (str_of(request, "client"), str_of(request, "op")) {
                ("mobile", "product_list") => or_error(mobile.product_list(page()), mobile_page),
                ("mobile", "product_detail") => {
                    or_error(mobile.product_detail(arg.as_str().unwrap()), mobile_detail)
                }
                ("web", "product_list") => or_error(web.product_list(page()), web_page),
                ("web", "product_detail") => {
                    or_error(web.product_detail(arg.as_str().unwrap()), web_detail)
                }
                other => panic!("unknown request {other:?}"),
            };
            assert_eq!(got, request["expected"], "{}: {request}", name(case));
        }
    }
}

fn messages(list: Vec<Message>) -> Value {
    json!(list
        .into_iter()
        .map(|m| json!({"id": m.id, "topic": m.topic, "payload": m.payload, "attempt": m.attempt}))
        .collect::<Vec<_>>())
}

#[test]
fn pubsub_fixture() {
    let fixture = load("pubsub");
    for case in cases(&fixture) {
        let clock = ManualClock::new(0);
        let mut broker =
            PubSubBroker::new(u64_of(case, "visibility_timeout_ms"), clock.clone()).unwrap();
        let expected = case["expected"].as_array().unwrap();
        for (i, op) in case["ops"].as_array().unwrap().iter().enumerate() {
            let got = match arg_str(op, 0) {
                "advance" => {
                    clock.advance(arg_u64(op, 1));
                    Value::Null
                }
                "subscribe" => or_error(broker.subscribe(arg_str(op, 1), arg_str(op, 2)), |_| {
                    Value::Null
                }),
                "unsubscribe" => json!(broker.unsubscribe(arg_str(op, 1))),
                "publish" => or_error(broker.publish(arg_str(op, 1), arg_str(op, 2)), |id| {
                    json!(id)
                }),
                "poll" => {
                    let max = usize::try_from(arg_u64(op, 2)).unwrap();
                    or_error(broker.poll(arg_str(op, 1), max), messages)
                }
                "ack" => or_error(broker.ack(arg_str(op, 1), arg_str(op, 2)), |b| json!(b)),
                "pending_count" => or_error(broker.pending_count(arg_str(op, 1)), |n| json!(n)),
                other => panic!("unknown op {other}"),
            };
            assert_eq!(got, expected[i], "{}: op {i} {op}", name(case));
        }
    }
}
