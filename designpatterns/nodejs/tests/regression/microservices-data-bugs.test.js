// Regression: named tests for bugs in the microservices data patterns that
// are easy to reintroduce. Each test name says which bug it guards against.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  CreditLimitExceededError, CustomerService, OrderService, SharedDatabase, SharedDatabaseOrderService,
} from '../../microservices/databaseperservice/database-per-service.js';
import {
  CatalogProjector, CatalogWriteModel, CommandRejectedError, ProductListView,
} from '../../microservices/cqrs/cqrs.js';
import {
  AccountService, ConcurrencyConflictError, EventStore, MoneyDeposited, MoneyWithdrawn,
} from '../../microservices/eventsourcing/event-sourcing.js';
import {
  IdempotentMessageConsumer, Message, RecordFirstConsumer,
} from '../../microservices/idempotentconsumer/idempotent-consumer.js';
import {
  DeadLetterQueue, Outcome, RetryingConsumer, WorkQueue,
} from '../../microservices/deadletterqueue/dead-letter-queue.js';

test('bug: shared customer table credit check ignored existing reservations', () => {
  // With a shared database both 60.00 orders pass "amount <= limit" and the
  // customer is over-committed; through the customer service's API the second is refused.
  const db = new SharedDatabase();
  db.customers.set('c1', { creditLimitCents: 10000, reservedCents: 0 });
  const shared = new SharedDatabaseOrderService(db);
  shared.placeOrder('o1', 'c1', 6000);
  shared.placeOrder('o2', 'c1', 6000);
  assert.equal(db.overCommitted('c1'), true);

  const customers = new CustomerService();
  customers.registerCustomer('c1', 10000);
  const orders = new OrderService(customers);
  orders.placeOrder('o1', 'c1', 6000);
  assert.throws(() => orders.placeOrder('o2', 'c1', 6000), CreditLimitExceededError);
  assert.equal(customers.availableCredit('c1'), 4000);
});

test('bug: a rejected credit reservation left a PLACED order behind', () => {
  const customers = new CustomerService();
  customers.registerCustomer('c1', 100);
  const orders = new OrderService(customers);
  assert.throws(() => orders.placeOrder('o1', 'c1', 101), CreditLimitExceededError);
  assert.equal(orders.getOrder('o1'), undefined);
});

test('bug: releasing credit twice (a retried compensation) freed it twice', () => {
  const customers = new CustomerService();
  customers.registerCustomer('c1', 1000);
  customers.reserveCredit('c1', 'o1', 400);
  customers.reserveCredit('c1', 'o2', 600);
  assert.equal(customers.releaseCredit('c1', 'o1'), true);
  assert.equal(customers.releaseCredit('c1', 'o1'), false);
  assert.equal(customers.availableCredit('c1'), 400);
});

test('bug: projecting twice applied every event twice (no checkpoint)', () => {
  const write = new CatalogWriteModel();
  const view = new ProductListView();
  const projector = new CatalogProjector(write, view);
  write.createProduct('p1', 'Mug', 'kitchen', 1200);
  write.adjustStock('p1', 1);
  assert.equal(projector.project(), 2);
  assert.equal(projector.project(), 0);
  assert.equal(view.checkpoint(), 2);
  assert.equal(view.listCategory('kitchen').length, 1);
});

test('bug: a rejected command still recorded an event', () => {
  const write = new CatalogWriteModel();
  write.createProduct('p1', 'Mug', 'kitchen', 1200);
  assert.throws(() => write.adjustStock('p1', -1), CommandRejectedError);
  assert.equal(write.lastPosition(), 1);
});

test('bug: a stale writer overdrew with an outdated balance (append without expected version)', () => {
  const store = new EventStore();
  const accounts = new AccountService(store);
  accounts.openAccount('a1', 'ann');
  accounts.deposit('a1', 1000);
  const first = accounts.load('a1');
  const second = accounts.load('a1'); // two concurrent requests
  store.append('a1', first.version, first.withdraw(1000));
  assert.throws(() => store.append('a1', second.version, second.withdraw(1000)),
    (e) => e instanceof ConcurrencyConflictError && e.expected === 2 && e.actual === 3);
  assert.equal(accounts.balance('a1'), 0);
});

test('bug: a conflicting append wrote part of its batch', () => {
  const store = new EventStore();
  store.append('s', 0, [new MoneyDeposited(1)]);
  assert.throws(() => store.append('s', 0, [new MoneyDeposited(2), new MoneyWithdrawn(1)]), ConcurrencyConflictError);
  assert.equal(store.version('s'), 1);
  assert.equal(store.readAll().length, 1);
});

/** A billing handler whose first call fails after writing. */
function flakyBilling() {
  let calls = 0;
  return (message, tx) => {
    calls += 1;
    tx.put('acct', tx.get('acct') + Number(message.body));
    if (calls === 1) throw new Error('database timeout');
  };
}

test('bug: recording the id before the effect lost the effect when it failed', () => {
  const buggy = new RecordFirstConsumer(flakyBilling());
  assert.throws(() => buggy.handle(new Message('m1', '500')), /database timeout/);
  assert.equal(buggy.handle(new Message('m1', '500')), false); // redelivery skipped...
  assert.equal(buggy.value('acct'), 0); // ...so the 500 is never charged

  const fixed = new IdempotentMessageConsumer(flakyBilling(), () => 0, 60000);
  assert.throws(() => fixed.handle(new Message('m1', '500')), /database timeout/);
  assert.equal(fixed.handle(new Message('m1', '500')), true);
  assert.equal(fixed.value('acct'), 500);
});

test('bug: a failed handler leaked its writes into the state', () => {
  const consumer = new IdempotentMessageConsumer((_m, tx) => {
    tx.put('a', 1);
    throw new Error('second write failed');
  }, () => 0, 1000);
  assert.throws(() => consumer.handle(new Message('m1', '')));
  assert.equal(consumer.value('a'), 0);
  assert.equal(consumer.remembered(), 0);
});

test('bug: a poison message retried at the head blocked the messages behind it', () => {
  const queue = new WorkQueue();
  const dlq = new DeadLetterQueue();
  queue.publish('bad', 'poison');
  queue.publish('good', 'ok');
  const consumer = new RetryingConsumer(queue, dlq, (m) => {
    if (m.body === 'poison') throw new Error('unparseable');
  }, 5);
  assert.equal(consumer.processNext().outcome, Outcome.RETRIED);
  assert.deepEqual(consumer.processNext(), { messageId: 'good', outcome: Outcome.ACKED, attempt: 1 });
});

test('bug: redrive kept the old attempt count, so the message died on its first new try', () => {
  const queue = new WorkQueue();
  const dlq = new DeadLetterQueue();
  queue.publish('m1', 'x');
  const consumer = new RetryingConsumer(queue, dlq, () => {
    throw new Error('bug');
  }, 2);
  consumer.drain();
  assert.equal(dlq.size(), 1);
  dlq.redrive(queue);
  const delivery = consumer.processNext();
  assert.equal(delivery.outcome, Outcome.RETRIED);
  assert.equal(delivery.attempt, 1);
});
