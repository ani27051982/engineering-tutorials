//! Saga whose steps call the facade's subsystems directly.
//!
//! The facade hides its own clean-up logic inside `place_order`; a saga makes
//! the same clean-up explicit as compensations, one per step. Both must leave
//! the subsystems in the same state when payment fails.
//!
//! Author: Animesh Kumar Dubey

use std::cell::{Cell, RefCell};

use designpatterns::microservices::saga::{Saga, SagaOutcome, SagaStatus};
use designpatterns::structural::facade::{Inventory, OrderFacade, Payment, Shipping};

struct Shop {
    inventory: RefCell<Inventory>,
    payment: RefCell<Payment>,
    shipping: RefCell<Shipping>,
}

fn shop(balance_cents: u64) -> Shop {
    let mut inventory = Inventory::new();
    inventory.restock("LAMP", 4);
    let mut payment = Payment::new();
    payment.set_balance("ann", balance_cents);
    Shop {
        inventory: RefCell::new(inventory),
        payment: RefCell::new(payment),
        shipping: RefCell::new(Shipping::new()),
    }
}

/// The order saga: reserve 2 lamps, charge 2 × 2500 cents, ship.
fn place_order_saga(shop: &Shop, address: &str) -> SagaOutcome {
    let payment_id = Cell::new(None);
    // Bind the saga to a local so it is dropped before `payment_id`, which its
    // closures borrow (a temporary at the end of the block would outlive it).
    let mut saga = Saga::new()
        .step(
            "reserve_stock",
            || {
                shop.inventory
                    .borrow_mut()
                    .reserve("LAMP", 2)
                    .map_err(|e| e.to_string())
            },
            || shop.inventory.borrow_mut().release("LAMP", 2),
        )
        .step(
            "charge_card",
            || {
                let id = shop
                    .payment
                    .borrow_mut()
                    .charge("ann", 5_000)
                    .map_err(|e| e.to_string())?;
                payment_id.set(Some(id));
                Ok(())
            },
            || {
                if let Some(id) = payment_id.take() {
                    // The id came from a successful charge, so the refund cannot miss.
                    let _ = shop.payment.borrow_mut().refund(id);
                }
            },
        )
        .step(
            "ship",
            || {
                shop.shipping
                    .borrow_mut()
                    .ship("ORD-1", address)
                    .map(|_| ())
                    .map_err(|e| e.to_string())
            },
            || {},
        );
    saga.run()
}

#[test]
fn successful_saga_changes_every_subsystem() {
    let shop = shop(10_000);
    let outcome = place_order_saga(&shop, "1 Main St");
    assert_eq!(outcome.status, SagaStatus::Completed);
    assert_eq!(
        outcome.log,
        vec!["do:reserve_stock", "do:charge_card", "do:ship"]
    );
    assert_eq!(shop.inventory.borrow().available("LAMP"), 2);
    assert_eq!(shop.payment.borrow().balance("ann"), 5_000);
    assert_eq!(shop.shipping.borrow().shipment_count(), 1);
}

#[test]
fn failing_payment_compensates_and_restores_stock() {
    let shop = shop(1_000); // cannot afford 5_000
    let outcome = place_order_saga(&shop, "1 Main St");
    assert_eq!(outcome.status, SagaStatus::Compensated);
    assert_eq!(
        outcome.log,
        vec!["do:reserve_stock", "fail:charge_card", "undo:reserve_stock"]
    );
    let (step, reason) = outcome.failure.expect("failure recorded");
    assert_eq!(step, "charge_card");
    assert!(reason.contains("declined"), "{reason}");
    assert_eq!(
        shop.inventory.borrow().available("LAMP"),
        4,
        "stock restored"
    );
    assert_eq!(shop.payment.borrow().balance("ann"), 1_000);
    assert_eq!(shop.shipping.borrow().shipment_count(), 0);
}

#[test]
fn failing_shipment_refunds_and_restores_stock() {
    let shop = shop(10_000);
    let outcome = place_order_saga(&shop, "");
    assert_eq!(
        outcome.log,
        vec![
            "do:reserve_stock",
            "do:charge_card",
            "fail:ship",
            "undo:charge_card",
            "undo:reserve_stock"
        ]
    );
    assert_eq!(shop.inventory.borrow().available("LAMP"), 4);
    assert_eq!(shop.payment.borrow().balance("ann"), 10_000);
}

#[test]
fn saga_and_facade_agree_on_the_end_state() {
    // Same failing order through both: the facade's hidden clean-up and the
    // saga's explicit compensations must leave identical subsystem state.
    let saga_shop = shop(1_000);
    place_order_saga(&saga_shop, "1 Main St");

    let mut inventory = Inventory::new();
    inventory.restock("LAMP", 4);
    let mut payment = Payment::new();
    payment.set_balance("ann", 1_000);
    let mut facade = OrderFacade::new(inventory, payment, Shipping::new());
    assert!(facade
        .place_order("ann", "LAMP", 2, 2_500, "1 Main St")
        .is_err());

    assert_eq!(
        facade.inventory().available("LAMP"),
        saga_shop.inventory.borrow().available("LAMP")
    );
    assert_eq!(
        facade.payment().balance("ann"),
        saga_shop.payment.borrow().balance("ann")
    );
}
