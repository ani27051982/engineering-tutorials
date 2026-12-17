//! Database per service → event store → work queue with DLQ → idempotent
//! consumer → CQRS view.
//!
//! The order service checks credit through the customer service's API and
//! records each accepted order as an `OrderPlaced` event in an event-sourced
//! store. A relay publishes the store's events to a work queue (at least
//! once, so one event arrives twice). A retrying consumer with a dead letter
//! queue hands each message to an idempotent billing consumer, whose handler
//! also removes the item from the catalogue's write model. The catalogue's
//! CQRS read model shows the stock change only after projection. An order for
//! an unknown product is a poison message: it ends in the DLQ and is redriven
//! once the product exists.
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::rc::Rc;

use designpatterns::microservices::circuitbreaker::ManualClock;
use designpatterns::microservices::cqrs::{CatalogProjector, CatalogWriteModel, ProductListView};
use designpatterns::microservices::databaseperservice::{
    CustomerService, OrderService, ServiceError,
};
use designpatterns::microservices::deadletterqueue::{
    DeadLetterQueue, Delivery, Outcome, QueueMessage, RetryingConsumer, WorkQueue,
};
use designpatterns::microservices::eventsourcing::{EventStore, EventStoreError};
use designpatterns::microservices::idempotentconsumer::{
    ConsumerTransaction, IdempotentMessageConsumer, Message,
};

/// The order service's event, stored in the event store.
#[derive(Debug, Clone, PartialEq, Eq)]
struct OrderPlaced {
    order_id: String,
    customer_id: String,
    amount_cents: i64,
    sku: String,
}

type BillingHandler = Box<dyn FnMut(&Message, &mut ConsumerTransaction) -> Result<(), String>>;
type Billing = IdempotentMessageConsumer<BillingHandler, ManualClock>;
type QueueHandler = Box<dyn FnMut(&QueueMessage) -> Result<(), String>>;

/// All the services of the flow, wired together in memory.
struct Shop {
    customers: CustomerService,
    orders: OrderService,
    events: EventStore<OrderPlaced>,
    catalog: Rc<RefCell<CatalogWriteModel>>,
    view: ProductListView,
    billing: Rc<RefCell<Billing>>,
    consumer: RetryingConsumer<QueueHandler>,
    queue: WorkQueue,
    dlq: DeadLetterQueue,
    relayed: u64,
}

impl Shop {
    fn new() -> Self {
        let customers = CustomerService::new();
        customers.register_customer("c1", 10_000).unwrap();
        customers.register_customer("c2", 3_000).unwrap();
        let orders = OrderService::new(customers.clone());

        let catalog = Rc::new(RefCell::new(CatalogWriteModel::new()));
        let mut view = ProductListView::new();
        {
            let mut c = catalog.borrow_mut();
            c.create_product("sku-1", "Mug", "kitchen", 1_200).unwrap();
            c.adjust_stock("sku-1", 2).unwrap();
            c.create_product("sku-2", "Lamp", "living", 4_000).unwrap();
            c.adjust_stock("sku-2", 1).unwrap();
            CatalogProjector.project(&c, &mut view);
        }

        let picking = Rc::clone(&catalog);
        let bill_and_pick: BillingHandler = Box::new(move |m, tx| {
            let mut parts = m.body.split(':');
            let (customer, amount, sku) = (
                parts.next().unwrap(),
                parts.next().unwrap(),
                parts.next().unwrap(),
            );
            tx.put(customer, tx.get(customer) + amount.parse::<i64>().unwrap());
            // Last step of the handler: if the product is unknown this fails
            // and the billing write above is rolled back with it.
            picking
                .borrow_mut()
                .adjust_stock(sku, -1)
                .map_err(|e| e.to_string())
        });
        let billing = Rc::new(RefCell::new(
            Billing::new(bill_and_pick, ManualClock::new(0), 60_000).unwrap(),
        ));
        let b = Rc::clone(&billing);
        let to_billing: QueueHandler = Box::new(move |m| {
            b.borrow_mut()
                .handle(&Message::new(&m.message_id, &m.body))
                .map(|_| ())
        });
        Shop {
            customers,
            orders,
            events: EventStore::new(),
            catalog,
            view,
            billing,
            consumer: RetryingConsumer::new(to_billing, 2).unwrap(),
            queue: WorkQueue::new(),
            dlq: DeadLetterQueue::new(),
            relayed: 0,
        }
    }

    fn place(
        &mut self,
        order_id: &str,
        customer_id: &str,
        amount_cents: i64,
        sku: &str,
    ) -> Result<(), ServiceError> {
        self.orders
            .place_order(order_id, customer_id, amount_cents)?;
        let event = OrderPlaced {
            order_id: order_id.into(),
            customer_id: customer_id.into(),
            amount_cents,
            sku: sku.into(),
        };
        self.events
            .append(&format!("order-{order_id}"), 0, vec![event])
            .unwrap();
        Ok(())
    }

    fn relay(&mut self, duplicate_first: bool) {
        for (i, recorded) in self.events.read_all(self.relayed).iter().enumerate() {
            let e = &recorded.event;
            let body = format!("{}:{}:{}", e.customer_id, e.amount_cents, e.sku);
            let message_id = format!("{}@{}", recorded.stream_id, recorded.version);
            self.queue.publish(&message_id, &body);
            if duplicate_first && i == 0 {
                self.queue.publish(&message_id, &body); // the broker redelivers: at least once
            }
            self.relayed = recorded.position;
        }
    }

    fn drain(&mut self) -> Vec<Delivery> {
        self.consumer.drain(&mut self.queue, &mut self.dlq)
    }

    fn project(&mut self) -> usize {
        CatalogProjector.project(&self.catalog.borrow(), &mut self.view)
    }

    fn in_stock(&self, category: &str) -> Vec<bool> {
        self.view
            .list_category(category)
            .iter()
            .map(|r| r.in_stock)
            .collect()
    }
}

#[test]
fn orders_flow_through_every_pattern() {
    let mut shop = Shop::new();
    shop.place("o1", "c1", 1_200, "sku-1").unwrap();
    // Refused by the customer service: no event is recorded.
    assert!(matches!(
        shop.place("o2", "c2", 4_000, "sku-2"),
        Err(ServiceError::CreditLimitExceeded { .. })
    ));
    shop.place("o3", "c1", 4_000, "sku-2").unwrap();
    shop.place("o4", "c1", 1_200, "sku-404").unwrap(); // credit is fine, but the product does not exist
    assert_eq!(shop.events.version("order-o2"), 0);
    assert_eq!(shop.customers.available_credit("c1"), Ok(3_600));

    // A retried request cannot record the same order twice: the stream moved on.
    let again = shop.events.read_stream("order-o1")[0].event.clone();
    assert!(matches!(
        shop.events.append("order-o1", 0, vec![again]),
        Err(EventStoreError::ConcurrencyConflict { .. })
    ));

    shop.relay(true);
    let deliveries: Vec<(String, Outcome, u32)> = shop
        .drain()
        .into_iter()
        .map(|d| (d.message_id, d.outcome, d.attempt))
        .collect();
    let expected = [
        ("order-o1@1", Outcome::Acked, 1),
        ("order-o1@1", Outcome::Acked, 1), // the duplicate: acknowledged, but skipped by billing
        ("order-o3@1", Outcome::Acked, 1),
        ("order-o4@1", Outcome::Retried, 1),
        ("order-o4@1", Outcome::DeadLettered, 2),
    ];
    assert_eq!(
        deliveries,
        expected.map(|(id, o, a)| (id.to_string(), o, a))
    );
    assert_eq!(shop.billing.borrow().value("c1"), 5_200);
    assert_eq!(shop.billing.borrow().duplicates(), 1);
    let [dead] = shop.dlq.entries() else {
        panic!("expected one dead letter")
    };
    assert_eq!((dead.message_id.as_str(), dead.attempts), ("order-o4@1", 2));
    assert!(dead.reason.contains("sku-404"), "{}", dead.reason);

    // The read model is eventually consistent: still the old stock...
    assert_eq!(shop.in_stock("living"), [true]);
    assert_eq!(CatalogProjector.lag(&shop.catalog.borrow(), &shop.view), 2);
    shop.project();
    // ...until the projection runs.
    assert_eq!(shop.in_stock("living"), [false]);
    assert_eq!(shop.in_stock("kitchen"), [true]);

    // Fix the cause (the product now exists), then redrive the dead letter.
    {
        let mut c = shop.catalog.borrow_mut();
        c.create_product("sku-404", "Kettle", "kitchen", 1_200)
            .unwrap();
        c.adjust_stock("sku-404", 5).unwrap();
    }
    assert_eq!(shop.dlq.redrive(&mut shop.queue), 1);
    let outcomes: Vec<Outcome> = shop.drain().into_iter().map(|d| d.outcome).collect();
    assert_eq!(outcomes, [Outcome::Acked]);
    assert_eq!(shop.billing.borrow().value("c1"), 6_400);
    shop.project();
    let skus: Vec<String> = shop
        .view
        .list_category("kitchen")
        .into_iter()
        .map(|r| r.sku)
        .collect();
    assert_eq!(skus, ["sku-1", "sku-404"]);
}

#[test]
fn relaying_twice_publishes_nothing_new() {
    let mut shop = Shop::new();
    shop.place("o1", "c1", 1_200, "sku-1").unwrap();
    shop.relay(false);
    shop.relay(false);
    assert_eq!(shop.queue.depth(), 1);
}
