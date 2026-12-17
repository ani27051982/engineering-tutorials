//! Outbox relay → observer EventBus → idempotent consumer.
//!
//! The relay's publisher is the in-process event bus. A billing consumer
//! subscribes to `order.placed` and must process every order exactly once,
//! even though the outbox only guarantees *at least once* delivery.
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::rc::Rc;

use designpatterns::behavioral::observer::EventBus;
use designpatterns::microservices::outbox::{
    EventStatus, IdempotentConsumer, OrderRecord, OutboxEvent, OutboxRelay, OutboxStore,
    PublishError,
};

struct World {
    store: OutboxStore,
    relay: OutboxRelay,
    bus: EventBus<OutboxEvent>,
    billing: Rc<RefCell<IdempotentConsumer>>,
}

fn world(orders: &[&str]) -> World {
    let mut store = OutboxStore::new();
    for id in orders {
        store
            .place_order(OrderRecord::new(id, "ann", 1_000))
            .expect("order saved");
    }
    let billing = Rc::new(RefCell::new(IdempotentConsumer::new()));
    let mut bus = EventBus::new();
    let sink = Rc::clone(&billing);
    bus.subscribe_with(
        "billing",
        "order.placed",
        move |_topic, event: &OutboxEvent| {
            sink.borrow_mut().handle(event);
        },
    );
    World {
        store,
        relay: OutboxRelay::new(),
        bus,
        billing,
    }
}

fn processed_ids(w: &World) -> Vec<u64> {
    w.billing
        .borrow()
        .processed()
        .iter()
        .map(|e| e.id)
        .collect()
}

#[test]
fn every_event_reaches_the_consumer_once() {
    let mut w = world(&["o1", "o2"]);
    let bus = &mut w.bus;
    let report = w.relay.run_once(&mut w.store, &mut |e: &OutboxEvent| {
        let delivered = bus.publish(&e.topic, e);
        assert_eq!(delivered, vec![format!("billing:evt-{}", e.id)]);
        Ok(())
    });
    assert_eq!(report.published, vec![1, 2]);
    assert_eq!(processed_ids(&w), vec![1, 2]);
}

#[test]
fn running_the_relay_twice_does_not_redeliver() {
    let mut w = world(&["o1", "o2", "o3"]);
    for _ in 0..2 {
        let bus = &mut w.bus;
        w.relay.run_once(&mut w.store, &mut |e: &OutboxEvent| {
            bus.publish(&e.topic, e);
            Ok(())
        });
    }
    assert_eq!(processed_ids(&w), vec![1, 2, 3]);
    assert_eq!(w.billing.borrow().duplicates(), 0);
    assert_eq!(w.relay.total_published(), 3);
}

#[test]
fn lost_acknowledgement_redelivers_and_consumer_deduplicates() {
    let mut w = world(&["o1", "o2", "o3"]);

    // Run 1: event 2 *is* delivered to the bus, but the broker's ack is lost,
    // so the relay sees an error and leaves it pending.
    {
        let bus = &mut w.bus;
        let report = w.relay.run_once(&mut w.store, &mut |e: &OutboxEvent| {
            bus.publish(&e.topic, e);
            if e.id == 2 {
                Err(PublishError("ack timeout".into()))
            } else {
                Ok(())
            }
        });
        assert_eq!(report.published, vec![1]);
        assert_eq!(w.store.event_status(2), Some(EventStatus::Pending));
        assert_eq!(w.store.event_status(3), Some(EventStatus::Pending));
    }

    // Run 2: event 2 is published again (a duplicate) and event 3 for the first time.
    {
        let bus = &mut w.bus;
        let report = w.relay.run_once(&mut w.store, &mut |e: &OutboxEvent| {
            bus.publish(&e.topic, e);
            Ok(())
        });
        assert_eq!(report.published, vec![2, 3]);
    }

    assert_eq!(
        processed_ids(&w),
        vec![1, 2, 3],
        "each event processed once"
    );
    assert_eq!(w.billing.borrow().duplicates(), 1);
    assert!(w.store.pending_events().is_empty());
}

#[test]
fn broker_down_then_up_delivers_everything_in_order() {
    let mut w = world(&["o1", "o2"]);
    let report = w.relay.run_once(&mut w.store, &mut |_: &OutboxEvent| {
        Err(PublishError("broker down".into()))
    });
    assert!(report.published.is_empty());
    assert!(processed_ids(&w).is_empty());

    let bus = &mut w.bus;
    w.relay.run_once(&mut w.store, &mut |e: &OutboxEvent| {
        bus.publish(&e.topic, e);
        Ok(())
    });
    assert_eq!(processed_ids(&w), vec![1, 2]);
}

#[test]
fn rolled_back_order_never_produces_an_event() {
    let mut w = world(&["o1"]);
    w.store.set_fail_event_writes(true);
    assert!(w
        .store
        .place_order(OrderRecord::new("o2", "bob", 5))
        .is_err());
    w.store.set_fail_event_writes(false);
    let bus = &mut w.bus;
    w.relay.run_once(&mut w.store, &mut |e: &OutboxEvent| {
        bus.publish(&e.topic, e);
        Ok(())
    });
    let aggregates: Vec<String> = w
        .billing
        .borrow()
        .processed()
        .iter()
        .map(|e| e.aggregate_id.clone())
        .collect();
    assert_eq!(aggregates, vec!["o1"]);
    assert!(w.store.order("o2").is_none());
}
