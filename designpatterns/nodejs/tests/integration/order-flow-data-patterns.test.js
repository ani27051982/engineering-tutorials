// Integration: database per service -> event-sourced store -> work queue with
// a dead letter queue -> idempotent consumer -> CQRS read model.
//
// The order service checks credit through the customer service's API and each
// accepted order is recorded as an OrderPlaced event. A relay publishes the
// store's events at least once (one of them twice). Billing is an idempotent
// consumer whose handler also takes the item out of the catalogue's write
// model; the read model shows the stock change only after projection. An order
// for an unknown product is a poison message: it ends in the DLQ and is
// redriven once the product exists.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { CreditLimitExceededError, CustomerService, OrderService } from '../../microservices/databaseperservice/database-per-service.js';
import { ConcurrencyConflictError, EventStore } from '../../microservices/eventsourcing/event-sourcing.js';
import { CatalogProjector, CatalogWriteModel, ProductListView } from '../../microservices/cqrs/cqrs.js';
import { IdempotentMessageConsumer, Message } from '../../microservices/idempotentconsumer/idempotent-consumer.js';
import { DeadLetterQueue, Outcome, RetryingConsumer, WorkQueue } from '../../microservices/deadletterqueue/dead-letter-queue.js';

/** The order service's event, kept in the event store. */
class OrderPlaced {
  constructor(orderId, customerId, amountCents, sku) {
    Object.assign(this, { orderId, customerId, amountCents, sku });
    Object.freeze(this);
  }
}

/** Every service of the flow, wired together in memory. */
function shop() {
  const customers = new CustomerService();
  customers.registerCustomer('c1', 10000);
  customers.registerCustomer('c2', 3000);
  const orders = new OrderService(customers);
  const events = new EventStore();

  const catalog = new CatalogWriteModel();
  const view = new ProductListView();
  const projector = new CatalogProjector(catalog, view);
  catalog.createProduct('sku-1', 'Mug', 'kitchen', 1200);
  catalog.adjustStock('sku-1', 2);
  catalog.createProduct('sku-2', 'Lamp', 'living', 4000);
  catalog.adjustStock('sku-2', 1);
  projector.project();

  const billing = new IdempotentMessageConsumer((message, tx) => {
    const [customer, amount, sku] = message.body.split(':');
    tx.put(customer, tx.get(customer) + Number(amount));
    // Last write of the handler: an unknown product throws here and the
    // billing write above is rolled back with it.
    catalog.adjustStock(sku, -1);
  }, () => 0, 60000);
  const queue = new WorkQueue();
  const dlq = new DeadLetterQueue();
  const consumer = new RetryingConsumer(queue, dlq, (m) => billing.handle(new Message(m.messageId, m.body)), 2);
  let relayed = 0;

  return {
    customers, events, catalog, view, projector, billing, queue, dlq, consumer,
    place(orderId, customerId, amountCents, sku) {
      orders.placeOrder(orderId, customerId, amountCents);
      events.append(`order-${orderId}`, 0, [new OrderPlaced(orderId, customerId, amountCents, sku)]);
    },
    relay({ duplicateFirst = false } = {}) {
      events.readAll(relayed).forEach((recorded, i) => {
        const e = recorded.event;
        const body = `${e.customerId}:${e.amountCents}:${e.sku}`;
        const messageId = `${recorded.streamId}@${recorded.version}`;
        queue.publish(messageId, body);
        if (duplicateFirst && i === 0) queue.publish(messageId, body); // the broker redelivers
        relayed = recorded.position;
      });
    },
  };
}

test('orders flow through every data pattern', () => {
  const s = shop();
  s.place('o1', 'c1', 1200, 'sku-1');
  assert.throws(() => s.place('o2', 'c2', 4000, 'sku-2'), CreditLimitExceededError); // no event
  s.place('o3', 'c1', 4000, 'sku-2');
  s.place('o4', 'c1', 1200, 'sku-404'); // credit is fine, the product does not exist
  assert.equal(s.events.version('order-o2'), 0);
  assert.equal(s.customers.availableCredit('c1'), 3600);

  // A retried request cannot record the same order twice: the stream moved on.
  assert.throws(() => s.events.append('order-o1', 0, [new OrderPlaced('o1', 'c1', 1200, 'sku-1')]),
    ConcurrencyConflictError);

  s.relay({ duplicateFirst: true });
  assert.deepEqual(s.consumer.drain().map((d) => [d.messageId, d.outcome, d.attempt]), [
    ['order-o1@1', Outcome.ACKED, 1],
    ['order-o1@1', Outcome.ACKED, 1], // the duplicate: acknowledged, but skipped by billing
    ['order-o3@1', Outcome.ACKED, 1],
    ['order-o4@1', Outcome.RETRIED, 1],
    ['order-o4@1', Outcome.DEAD_LETTERED, 2],
  ]);
  assert.equal(s.billing.value('c1'), 5200);
  assert.equal(s.billing.duplicates(), 1);
  const [dead] = s.dlq.entries();
  assert.equal(s.dlq.size(), 1);
  assert.equal(dead.messageId, 'order-o4@1');
  assert.equal(dead.attempts, 2);
  assert.match(dead.reason, /sku-404/);

  // Eventually consistent: the view shows the old stock until the projection runs.
  assert.deepEqual(s.view.listCategory('living').map((r) => r.inStock), [true]);
  assert.equal(s.projector.lag(), 2);
  s.projector.project();
  assert.deepEqual(s.view.listCategory('living').map((r) => r.inStock), [false]);
  assert.deepEqual(s.view.listCategory('kitchen').map((r) => r.inStock), [true]);

  // Fix the cause, then redrive the dead letter.
  s.catalog.createProduct('sku-404', 'Kettle', 'kitchen', 1200);
  s.catalog.adjustStock('sku-404', 5);
  assert.equal(s.dlq.redrive(s.queue), 1);
  assert.deepEqual(s.consumer.drain().map((d) => d.outcome), [Outcome.ACKED]);
  assert.equal(s.billing.value('c1'), 6400);
  s.projector.project();
  assert.deepEqual(s.view.listCategory('kitchen').map((r) => r.sku), ['sku-1', 'sku-404']);
});

test('relaying twice publishes nothing new', () => {
  const s = shop();
  s.place('o1', 'c1', 1200, 'sku-1');
  s.relay();
  s.relay();
  assert.equal(s.queue.depth(), 1);
});
