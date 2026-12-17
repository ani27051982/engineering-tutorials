//! Fixture cases for the microservices data patterns (database per service,
//! CQRS, event sourcing, idempotent consumer, dead letter queue).
//!
//! Each case is an operation script: `ops[i]` is run and its result compared
//! with `expected[i]`, where `null` means "returns nothing" and `"error"`
//! means "must fail". The rules are in
//! `designpatterns/contracts/microservices_data.md`.
//!
//! Author: Animesh Kumar Dubey

use std::cell::Cell;
use std::rc::Rc;

use serde_json::{json, Value};

use crate::fixtures::{cases, load, name};
use designpatterns::microservices::circuitbreaker::ManualClock;
use designpatterns::microservices::cqrs::{CatalogProjector, CatalogWriteModel, ProductListView};
use designpatterns::microservices::databaseperservice::{CustomerService, OrderService};
use designpatterns::microservices::deadletterqueue::{
    DeadLetterQueue, QueueMessage, RetryingConsumer, WorkQueue,
};
use designpatterns::microservices::eventsourcing::{AccountEvent, AccountService, EventStore};
use designpatterns::microservices::idempotentconsumer::{
    ConsumerTransaction, IdempotentMessageConsumer, Message,
};

fn s(op: &Value, i: usize) -> &str {
    op[i]
        .as_str()
        .unwrap_or_else(|| panic!("op argument {i} is not a string: {op}"))
}

fn n(op: &Value, i: usize) -> i64 {
    op[i]
        .as_i64()
        .unwrap_or_else(|| panic!("op argument {i} is not an integer: {op}"))
}

/// `Ok(v)` becomes `v`; any error becomes `"error"`.
fn or_error<T, E>(result: Result<T, E>, ok: impl FnOnce(T) -> Value) -> Value {
    result.map_or_else(|_| json!("error"), ok)
}

/// Runs every case of `fixture` through `run_op`, built fresh per case by `setup`.
fn replay<S>(
    fixture: &str,
    mut setup: impl FnMut(&Value) -> S,
    run_op: impl Fn(&mut S, &Value) -> Value,
) {
    let fixture = load(fixture);
    for case in cases(&fixture) {
        let mut state = setup(case);
        let ops = case["ops"].as_array().expect("ops");
        let expected = case["expected"].as_array().expect("expected");
        assert_eq!(ops.len(), expected.len(), "{}", name(case));
        for (i, (op, want)) in ops.iter().zip(expected).enumerate() {
            let got = run_op(&mut state, op);
            assert_eq!(&got, want, "case {:?}, op {i} {op}", name(case));
        }
    }
}

#[test]
fn databaseperservice_fixture() {
    replay(
        "databaseperservice",
        |_| {
            let customers = CustomerService::new();
            (customers.clone(), OrderService::new(customers))
        },
        |(customers, orders), op| match s(op, 0) {
            "register_customer" => {
                or_error(customers.register_customer(s(op, 1), n(op, 2)), |()| {
                    Value::Null
                })
            }
            "place_order" => or_error(orders.place_order(s(op, 1), s(op, 2), n(op, 3)), |_| {
                Value::Null
            }),
            "cancel_order" => or_error(orders.cancel_order(s(op, 1)), |()| Value::Null),
            "order_status" => or_error(orders.order_status(s(op, 1)), |st| json!(st.as_str())),
            "available_credit" => or_error(customers.available_credit(s(op, 1)), |c| json!(c)),
            "reserve_credit" => or_error(
                customers.reserve_credit(s(op, 1), s(op, 2), n(op, 3)),
                |()| Value::Null,
            ),
            "release_credit" => {
                or_error(customers.release_credit(s(op, 1), s(op, 2)), |b| json!(b))
            }
            other => panic!("unknown op {other}"),
        },
    );
}

#[test]
fn cqrs_fixture() {
    replay(
        "cqrs",
        |_| (CatalogWriteModel::new(), ProductListView::new()),
        |(write, view), op| {
            match s(op, 0) {
            "create_product" => {
                or_error(write.create_product(s(op, 1), s(op, 2), s(op, 3), n(op, 4)), |()| Value::Null)
            }
            "change_price" => or_error(write.change_price(s(op, 1), n(op, 2)), |()| Value::Null),
            "adjust_stock" => or_error(write.adjust_stock(s(op, 1), n(op, 2)), |()| Value::Null),
            "project" => json!(CatalogProjector.project(write, view)),
            "lag" => json!(CatalogProjector.lag(write, view)),
            "list_category" => Value::Array(
                view.list_category(s(op, 1))
                    .into_iter()
                    .map(|r| json!({"sku": r.sku, "name": r.name, "price_cents": r.price_cents, "in_stock": r.in_stock}))
                    .collect(),
            ),
            "categories" => json!(view.categories()),
            other => panic!("unknown op {other}"),
        }
        },
    );
}

#[test]
fn eventsourcing_fixture() {
    replay(
        "eventsourcing",
        |_| AccountService::new(EventStore::new()),
        |accounts, op| match s(op, 0) {
            "open" => or_error(accounts.open_account(s(op, 1), s(op, 2)), |v| json!(v)),
            "deposit" => or_error(accounts.deposit(s(op, 1), n(op, 2)), |v| json!(v)),
            "withdraw" => or_error(accounts.withdraw(s(op, 1), n(op, 2)), |v| json!(v)),
            "close" => or_error(accounts.close_account(s(op, 1)), |v| json!(v)),
            "balance" => or_error(accounts.balance(s(op, 1)), |b| json!(b)),
            "version" => json!(accounts.store().version(s(op, 1))),
            "history" => json!(accounts.history(s(op, 1))),
            "append_deposit" => {
                let expected = u64::try_from(n(op, 2)).expect("expected version");
                let event = AccountEvent::MoneyDeposited {
                    amount_cents: n(op, 3),
                };
                or_error(
                    accounts.store_mut().append(s(op, 1), expected, vec![event]),
                    |v| json!(v),
                )
            }
            other => panic!("unknown op {other}"),
        },
    );
}

#[test]
fn idempotentconsumer_fixture() {
    replay(
        "idempotentconsumer",
        |case| {
            let clock = ManualClock::new(0);
            let fail_next = Rc::new(Cell::new(false));
            let armed = Rc::clone(&fail_next);
            // Body "<account>:<amount>": adds the amount; amount <= 0 fails.
            // When armed, it fails after writing (and disarms).
            let handler = move |m: &Message, tx: &mut ConsumerTransaction| {
                let (account, amount) = m.body.split_once(':').ok_or("bad body")?;
                let amount: i64 = amount.parse().map_err(|_| "bad amount")?;
                if amount <= 0 {
                    return Err(format!("invalid amount {amount}"));
                }
                tx.put(account, tx.get(account) + amount);
                if armed.replace(false) {
                    return Err("simulated failure after the write".to_string());
                }
                Ok(())
            };
            let retention = case["retention_ms"].as_u64().expect("retention_ms");
            let consumer =
                IdempotentMessageConsumer::new(handler, clock.clone(), retention).unwrap();
            (consumer, clock, fail_next)
        },
        |(consumer, clock, fail_next), op| match s(op, 0) {
            "handle" => or_error(consumer.handle(&Message::new(s(op, 1), s(op, 2))), |b| {
                json!(b)
            }),
            "fail_next" => {
                fail_next.set(true);
                Value::Null
            }
            "balance" => json!(consumer.value(s(op, 1))),
            "advance" => {
                clock.advance(u64::try_from(n(op, 1)).unwrap());
                Value::Null
            }
            "remembered" => json!(consumer.remembered()),
            "duplicates" => json!(consumer.duplicates()),
            other => panic!("unknown op {other}"),
        },
    );
}

/// Body starting with "poison" fails until the fix is deployed; "flaky:N"
/// fails while the attempt is <= N.
fn dlq_handler(fixed: &Cell<bool>, m: &QueueMessage) -> Result<(), String> {
    if m.body.starts_with("poison") && !fixed.get() {
        return Err(format!("cannot process {}", m.body));
    }
    if let Some(n) = m.body.strip_prefix("flaky:") {
        if m.attempts <= n.parse::<u32>().expect("flaky:N") {
            return Err("temporary failure".to_string());
        }
    }
    Ok(())
}

fn delivery_json(d: &designpatterns::microservices::deadletterqueue::Delivery) -> Value {
    json!({"id": d.message_id, "outcome": d.outcome.as_str(), "attempt": d.attempt})
}

#[test]
fn deadletterqueue_fixture() {
    let fixture = load("deadletterqueue");
    for bad in fixture["invalid_max_attempts"].as_array().unwrap() {
        // A negative count cannot even be expressed as u32; 0 is refused.
        let accepted = u32::try_from(bad.as_i64().unwrap())
            .is_ok_and(|m| RetryingConsumer::new(|_: &QueueMessage| Ok(()), m).is_ok());
        assert!(!accepted, "max_attempts {bad} must be rejected");
    }
    replay(
        "deadletterqueue",
        |case| {
            let fixed = Rc::new(Cell::new(false));
            let f = Rc::clone(&fixed);
            let max = u32::try_from(case["max_attempts"].as_u64().unwrap()).unwrap();
            let consumer =
                RetryingConsumer::new(move |m: &QueueMessage| dlq_handler(&f, m), max).unwrap();
            (consumer, WorkQueue::new(), DeadLetterQueue::new(), fixed)
        },
        |(consumer, queue, dlq, fixed), op| {
            match s(op, 0) {
            "publish" => {
                queue.publish(s(op, 1), s(op, 2));
                Value::Null
            }
            "process" => consumer.process_next(queue, dlq).map_or(Value::Null, |d| delivery_json(&d)),
            "drain" => Value::Array(consumer.drain(queue, dlq).iter().map(delivery_json).collect()),
            "dead_letters" => Value::Array(
                dlq.entries()
                    .iter()
                    .map(|l| json!({"id": l.message_id, "body": l.body, "reason": l.reason, "attempts": l.attempts}))
                    .collect(),
            ),
            "deploy_fix" => {
                fixed.set(true);
                Value::Null
            }
            "redrive" => json!(dlq.redrive(queue)),
            "depth" => json!(queue.depth()),
            "processed" => json!(consumer.acked()),
            other => panic!("unknown op {other}"),
        }
        },
    );
}
