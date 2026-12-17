//! Named regression tests for the microservices data patterns: one per bug
//! that is easy to reintroduce. The test name is the bug.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::microservices::circuitbreaker::ManualClock;
use designpatterns::microservices::cqrs::{CatalogProjector, CatalogWriteModel, ProductListView};
use designpatterns::microservices::databaseperservice::{
    CustomerService, OrderService, ServiceError, SharedCustomerRow, SharedDatabase,
    SharedDatabaseOrderService,
};
use designpatterns::microservices::deadletterqueue::{
    DeadLetterQueue, Outcome, QueueMessage, RetryingConsumer, WorkQueue,
};
use designpatterns::microservices::eventsourcing::{
    AccountEvent, AccountService, EventStore, EventStoreError,
};
use designpatterns::microservices::idempotentconsumer::{
    ConsumerTransaction, IdempotentMessageConsumer, Message, RecordFirstConsumer,
};

// -- databaseperservice ------------------------------------------------------

/// Bug: an order service reading the customer table re-implements the
/// credit rule as "amount <= limit" and ignores existing reservations.
#[test]
fn shared_table_credit_check_ignores_existing_reservations() {
    let mut db = SharedDatabase::new();
    db.customers.insert(
        "c1".into(),
        SharedCustomerRow {
            credit_limit_cents: 10_000,
            reserved_cents: 0,
        },
    );
    let shared = SharedDatabaseOrderService;
    shared.place_order(&mut db, "o1", "c1", 6_000).unwrap();
    shared.place_order(&mut db, "o2", "c1", 6_000).unwrap();
    assert!(db.over_committed("c1"));

    let customers = CustomerService::new();
    customers.register_customer("c1", 10_000).unwrap();
    let mut orders = OrderService::new(customers.clone());
    orders.place_order("o1", "c1", 6_000).unwrap();
    assert!(matches!(
        orders.place_order("o2", "c1", 6_000),
        Err(ServiceError::CreditLimitExceeded { .. })
    ));
    assert_eq!(customers.available_credit("c1"), Ok(4_000));
}

/// Bug: storing the order before asking for credit leaves a PLACED order
/// without credit behind.
#[test]
fn rejected_credit_reservation_must_not_leave_an_order_behind() {
    let customers = CustomerService::new();
    customers.register_customer("c1", 100).unwrap();
    let mut orders = OrderService::new(customers);
    assert!(orders.place_order("o1", "c1", 101).is_err());
    assert!(orders.get_order("o1").is_none());
}

/// Bug: a retried release (e.g. after a timeout) gives the customer extra credit.
#[test]
fn release_credit_twice_must_not_free_credit_twice() {
    let customers = CustomerService::new();
    customers.register_customer("c1", 1_000).unwrap();
    customers.reserve_credit("c1", "o1", 400).unwrap();
    customers.reserve_credit("c1", "o2", 600).unwrap();
    assert_eq!(customers.release_credit("c1", "o1"), Ok(true));
    assert_eq!(customers.release_credit("c1", "o1"), Ok(false));
    assert_eq!(customers.available_credit("c1"), Ok(400));
}

// -- cqrs ----------------------------------------------------------------------

/// Bug: a projector that replays from the start instead of from its checkpoint.
#[test]
fn projecting_twice_must_not_apply_an_event_twice() {
    let (mut write, mut view) = (CatalogWriteModel::new(), ProductListView::new());
    write.create_product("p1", "Mug", "kitchen", 1_200).unwrap();
    write.adjust_stock("p1", 1).unwrap();
    assert_eq!(CatalogProjector.project(&write, &mut view), 2);
    assert_eq!(CatalogProjector.project(&write, &mut view), 0);
    assert_eq!(view.checkpoint(), 2);
    assert_eq!(view.list_category("kitchen").len(), 1);
}

/// Bug: appending the event before validating, so the read side shows a
/// refused change.
#[test]
fn rejected_command_must_not_record_an_event() {
    let mut write = CatalogWriteModel::new();
    write.create_product("p1", "Mug", "kitchen", 1_200).unwrap();
    assert!(write.adjust_stock("p1", -1).is_err());
    assert_eq!(write.last_position(), 1);
}

// -- eventsourcing -------------------------------------------------------------

/// Bug: appending without the expected version lets two withdrawals both
/// pass the balance check.
#[test]
fn stale_writer_cannot_overdraw_with_an_outdated_balance() {
    let mut accounts = AccountService::new(EventStore::new());
    accounts.open_account("a1", "ann").unwrap();
    accounts.deposit("a1", 1_000).unwrap();
    let (first, second) = (accounts.load("a1"), accounts.load("a1")); // two concurrent requests
    let store = accounts.store_mut();
    store
        .append("a1", first.version, first.withdraw(1_000).unwrap())
        .unwrap();
    let conflict = store.append("a1", second.version, second.withdraw(1_000).unwrap());
    assert!(matches!(
        conflict,
        Err(EventStoreError::ConcurrencyConflict {
            expected: 2,
            actual: 3,
            ..
        })
    ));
    assert_eq!(accounts.balance("a1"), Ok(0));
}

/// Bug: writing events one by one and failing half-way through a batch.
#[test]
fn conflicting_append_must_write_none_of_its_events() {
    let mut store = EventStore::new();
    store
        .append(
            "s",
            0,
            vec![AccountEvent::MoneyDeposited { amount_cents: 1 }],
        )
        .unwrap();
    let batch = vec![
        AccountEvent::MoneyDeposited { amount_cents: 2 },
        AccountEvent::MoneyWithdrawn { amount_cents: 1 },
    ];
    assert!(store.append("s", 0, batch).is_err());
    assert_eq!(store.version("s"), 1);
    assert_eq!(store.read_all(0).len(), 1);
}

// -- idempotentconsumer --------------------------------------------------------

/// A billing handler whose first call fails after writing.
fn flaky_billing() -> impl FnMut(&Message, &mut ConsumerTransaction) -> Result<(), String> {
    let mut calls = 0;
    move |m, tx| {
        calls += 1;
        tx.put("acct", tx.get("acct") + m.body.parse::<i64>().unwrap());
        if calls == 1 {
            return Err("database timeout".into());
        }
        Ok(())
    }
}

/// Bug: id recorded first; the effect fails; the redelivery is skipped; the
/// charge is lost.
#[test]
fn recording_the_id_before_the_effect_loses_the_effect_when_it_fails() {
    let mut buggy = RecordFirstConsumer::new(flaky_billing());
    assert!(buggy.handle(&Message::new("m1", "500")).is_err());
    assert_eq!(buggy.handle(&Message::new("m1", "500")), Ok(false)); // redelivery skipped...
    assert_eq!(buggy.value("acct"), 0); // ...so the 500 is never charged

    let mut fixed =
        IdempotentMessageConsumer::new(flaky_billing(), ManualClock::new(0), 60_000).unwrap();
    assert!(fixed.handle(&Message::new("m1", "500")).is_err());
    assert_eq!(fixed.handle(&Message::new("m1", "500")), Ok(true));
    assert_eq!(fixed.value("acct"), 500);
}

/// Bug: applying writes as the handler makes them, so a failure leaves half
/// an effect.
#[test]
fn failed_handler_writes_must_not_leak_into_state() {
    let mut consumer = IdempotentMessageConsumer::new(
        |_: &Message, tx: &mut ConsumerTransaction| {
            tx.put("a", 1);
            Err("second write failed".to_string())
        },
        ManualClock::new(0),
        1_000,
    )
    .unwrap();
    assert!(consumer.handle(&Message::new("m1", "")).is_err());
    assert_eq!(consumer.value("a"), 0);
    assert_eq!(consumer.remembered(), 0);
}

// -- deadletterqueue -----------------------------------------------------------

/// Bug: retrying the head message in place, so one poison message stalls
/// the queue.
#[test]
fn poison_message_must_not_block_the_messages_behind_it() {
    let (mut queue, mut dlq) = (WorkQueue::new(), DeadLetterQueue::new());
    queue.publish("bad", "poison");
    queue.publish("good", "ok");
    let mut consumer = RetryingConsumer::new(
        |m: &QueueMessage| {
            if m.body == "poison" {
                Err("unparseable".to_string())
            } else {
                Ok(())
            }
        },
        5,
    )
    .unwrap();
    let first = consumer.process_next(&mut queue, &mut dlq).unwrap();
    let second = consumer.process_next(&mut queue, &mut dlq).unwrap();
    assert_eq!(first.outcome, Outcome::Retried);
    assert_eq!(
        (second.message_id.as_str(), second.outcome),
        ("good", Outcome::Acked)
    );
}

/// Bug: redriving with the old attempt count, so the message dies again on
/// its first try.
#[test]
fn redrive_must_reset_the_attempt_count() {
    let (mut queue, mut dlq) = (WorkQueue::new(), DeadLetterQueue::new());
    queue.publish("m1", "x");
    let mut consumer = RetryingConsumer::new(|_: &QueueMessage| Err("bug".to_string()), 2).unwrap();
    consumer.drain(&mut queue, &mut dlq);
    assert_eq!(dlq.size(), 1);
    dlq.redrive(&mut queue);
    let delivery = consumer.process_next(&mut queue, &mut dlq).unwrap();
    assert_eq!((delivery.outcome, delivery.attempt), (Outcome::Retried, 1));
}
