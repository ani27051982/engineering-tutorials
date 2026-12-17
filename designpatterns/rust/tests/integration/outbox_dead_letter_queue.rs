//! Transactional outbox → work queue with DLQ → idempotent consumer.
//!
//! The outbox relay publishes `order.placed` events to a work queue. A lost
//! acknowledgement makes the relay publish an event twice; the idempotent
//! consumer charges it once. An order from a blocked customer cannot be
//! billed: it is retried, then parked in the dead letter queue while the
//! other orders keep flowing.
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::rc::Rc;

use designpatterns::microservices::circuitbreaker::ManualClock;
use designpatterns::microservices::deadletterqueue::{
    DeadLetterQueue, Outcome, QueueMessage, RetryingConsumer, WorkQueue,
};
use designpatterns::microservices::idempotentconsumer::{
    ConsumerTransaction, IdempotentMessageConsumer, Message,
};
use designpatterns::microservices::outbox::{
    OrderRecord, OutboxEvent, OutboxRelay, OutboxStore, PublishError,
};

const BLOCKED: [&str; 1] = ["mallory"];

/// Body "<customer>:<amount>": adds the amount unless the customer is blocked.
fn charge(m: &Message, tx: &mut ConsumerTransaction) -> Result<(), String> {
    let (customer, amount) = m.body.split_once(':').unwrap();
    if BLOCKED.contains(&customer) {
        return Err(format!("customer {customer} is blocked"));
    }
    tx.put(customer, tx.get(customer) + amount.parse::<i64>().unwrap());
    Ok(())
}

#[test]
fn outbox_duplicates_are_charged_once_and_poison_goes_to_the_dlq() {
    let mut store = OutboxStore::new();
    store
        .place_order(OrderRecord::new("o1", "ann", 500))
        .unwrap();
    store
        .place_order(OrderRecord::new("o2", "mallory", 900))
        .unwrap();
    store
        .place_order(OrderRecord::new("o3", "ann", 250))
        .unwrap();

    let (mut queue, mut dlq) = (WorkQueue::new(), DeadLetterQueue::new());
    let billing = Rc::new(RefCell::new(
        IdempotentMessageConsumer::new(charge, ManualClock::new(0), 60_000).unwrap(),
    ));
    let b = Rc::clone(&billing);
    let mut consumer = RetryingConsumer::new(
        move |m: &QueueMessage| {
            b.borrow_mut()
                .handle(&Message::new(&m.message_id, &m.body))
                .map(|_| ())
        },
        3,
    )
    .unwrap();

    // The outbox payload is "<order id>:<customer>:<total>"; the queue
    // message is "<customer>:<total>" with the event id as message id.
    let mut ack_lost_once = true;
    let mut publish = |e: &OutboxEvent| -> Result<(), PublishError> {
        let (_, rest) = e.payload.split_once(':').unwrap();
        queue.publish(&e.to_string(), rest);
        if std::mem::take(&mut ack_lost_once) {
            // Delivered, but the broker's ack is lost: the relay keeps it pending.
            return Err(PublishError("ack lost".into()));
        }
        Ok(())
    };
    let mut relay = OutboxRelay::new();
    let first = relay.run_once(&mut store, &mut publish);
    assert!(first.published.is_empty());
    assert_eq!(first.failed.map(|(id, _)| id), Some(1));
    assert_eq!(relay.run_once(&mut store, &mut publish).published.len(), 3); // evt-1 again
    assert_eq!(queue.depth(), 4);

    let deliveries = consumer.drain(&mut queue, &mut dlq);
    assert_eq!(billing.borrow().value("ann"), 750);
    assert_eq!(billing.borrow().duplicates(), 1);
    let acked: Vec<&str> = deliveries
        .iter()
        .filter(|d| d.outcome == Outcome::Acked)
        .map(|d| d.message_id.as_str())
        .collect();
    assert_eq!(acked, ["evt-1", "evt-1", "evt-3"]);
    let [dead] = dlq.entries() else {
        panic!("expected one dead letter")
    };
    assert_eq!(
        (
            dead.message_id.as_str(),
            dead.attempts,
            dead.reason.as_str()
        ),
        ("evt-2", 3, "customer mallory is blocked")
    );
    assert!(store.pending_events().is_empty());
}
