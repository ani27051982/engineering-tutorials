// Integration: transactional outbox -> work queue with a dead letter queue ->
// idempotent consumer. A lost broker acknowledgement makes the relay publish
// an event twice; the idempotent consumer charges it once. An order from a
// blocked customer cannot be billed: it is retried, then parked in the dead
// letter queue while the other orders keep flowing.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { OrderStore, OutboxRelay } from '../../microservices/outbox/outbox.js';
import { IdempotentMessageConsumer, Message } from '../../microservices/idempotentconsumer/idempotent-consumer.js';
import { DeadLetterQueue, Outcome, RetryingConsumer, WorkQueue } from '../../microservices/deadletterqueue/dead-letter-queue.js';

const BLOCKED = new Set(['mallory']);

function charge(message, tx) {
  const [customer, amount] = message.body.split(':');
  if (BLOCKED.has(customer)) throw new Error(`customer ${customer} is blocked`);
  tx.put(customer, tx.get(customer) + Number(amount));
}

test('outbox duplicates are charged once and poison goes to the dead letter queue', async () => {
  const store = new OrderStore();
  store.placeOrder({ id: 'o1', customerId: 'ann', totalCents: 500 });
  store.placeOrder({ id: 'o2', customerId: 'mallory', totalCents: 900 });
  store.placeOrder({ id: 'o3', customerId: 'ann', totalCents: 250 });

  const queue = new WorkQueue();
  const dlq = new DeadLetterQueue();
  const billing = new IdempotentMessageConsumer(charge, () => 0, 60000);
  const consumer = new RetryingConsumer(queue, dlq, (m) => billing.handle(new Message(m.messageId, m.body)), 3);

  // The broker receives the first event but the acknowledgement is lost, so
  // the relay leaves it pending and publishes it again: an at-least-once duplicate.
  let loseAck = true;
  const relay = new OutboxRelay(store, (event) => {
    queue.publish(event.id, `${event.payload.customerId}:${event.payload.totalCents}`);
    if (loseAck) {
      loseAck = false;
      throw new Error('ack timeout');
    }
  });
  assert.equal((await relay.runOnce()).failed, true);
  assert.equal((await relay.runOnce()).published, 3);
  assert.equal(queue.depth(), 4);

  const deliveries = consumer.drain();
  assert.equal(billing.value('ann'), 750);
  assert.equal(billing.duplicates(), 1);
  assert.deepEqual(deliveries.filter((d) => d.outcome === Outcome.ACKED).map((d) => d.messageId),
    ['evt-1', 'evt-1', 'evt-3']);
  assert.deepEqual(dlq.entries(),
    [{ messageId: 'evt-2', body: 'mallory:900', reason: 'customer mallory is blocked', attempts: 3 }]);
  assert.deepEqual(store.pendingEvents(), []);
});
