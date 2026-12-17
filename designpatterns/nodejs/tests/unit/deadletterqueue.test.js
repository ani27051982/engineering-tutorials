// Unit tests: microservices/deadletterqueue
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  DeadLetterQueue, Outcome, RetryingConsumer, WorkQueue,
} from '../../microservices/deadletterqueue/dead-letter-queue.js';

function setup(handler, maxAttempts = 3) {
  const queue = new WorkQueue();
  const dlq = new DeadLetterQueue();
  return { queue, dlq, consumer: new RetryingConsumer(queue, dlq, handler, maxAttempts) };
}

const poison = (m) => {
  if (m.body.startsWith('poison')) throw new Error(`cannot process ${m.body}`);
};

test('a successful message is acked on its first attempt', () => {
  const { queue, consumer } = setup(poison);
  queue.publish('m1', 'hello');
  assert.deepEqual(consumer.processNext(), { messageId: 'm1', outcome: Outcome.ACKED, attempt: 1 });
  assert.deepEqual(consumer.acked(), ['m1']);
  assert.equal(consumer.processNext(), null);
});

test('a poison message is retried, then dead-lettered with its reason', () => {
  const { queue, dlq, consumer } = setup(poison, 3);
  queue.publish('m1', 'poison');
  assert.deepEqual(consumer.drain().map((d) => [d.outcome, d.attempt]),
    [[Outcome.RETRIED, 1], [Outcome.RETRIED, 2], [Outcome.DEAD_LETTERED, 3]]);
  assert.deepEqual(dlq.entries(), [{ messageId: 'm1', body: 'poison', reason: 'cannot process poison', attempts: 3 }]);
  assert.equal(queue.depth(), 0);
});

test('a retry goes to the tail of the queue', () => {
  const { queue, consumer } = setup(poison);
  queue.publish('bad', 'poison');
  queue.publish('m2', 'a');
  queue.publish('m3', 'b');
  assert.deepEqual(consumer.drain().map((d) => d.messageId), ['bad', 'm2', 'm3', 'bad', 'bad']);
  assert.deepEqual(consumer.acked(), ['m2', 'm3']);
});

test('the handler sees the current attempt number', () => {
  const seen = [];
  const { queue, consumer } = setup((m) => {
    seen.push(m.attempts);
    if (m.attempts < 2) throw new Error('not yet');
  });
  queue.publish('m1', 'x');
  consumer.drain();
  assert.deepEqual(seen, [1, 2]);
});

test('redrive returns dead letters with a fresh budget', () => {
  let fixed = false;
  const { queue, dlq, consumer } = setup((m) => {
    if (!fixed) poison(m);
  }, 2);
  queue.publish('m1', 'poison-a');
  queue.publish('m2', 'poison-b');
  consumer.drain();
  assert.equal(dlq.size(), 2);
  fixed = true;
  assert.equal(dlq.redrive(queue), 2);
  assert.equal(dlq.size(), 0);
  assert.equal(queue.depth(), 2);
  assert.deepEqual(consumer.drain().map((d) => [d.messageId, d.outcome, d.attempt]),
    [['m1', Outcome.ACKED, 1], ['m2', Outcome.ACKED, 1]]);
  assert.equal(dlq.redrive(queue), 0);
});

test('publishing the same id twice delivers it twice', () => {
  const { queue, consumer } = setup(() => {});
  queue.publish('m1', 'x');
  queue.publish('m1', 'x');
  assert.deepEqual(consumer.drain().map((d) => d.messageId), ['m1', 'm1']);
});

test('one attempt means no retries', () => {
  const { queue, dlq, consumer } = setup(poison, 1);
  queue.publish('m1', 'poison');
  assert.equal(consumer.processNext().outcome, Outcome.DEAD_LETTERED);
  assert.equal(dlq.size(), 1);
});

test('maxAttempts must be at least one', () => {
  for (const maxAttempts of [0, -1]) {
    assert.throws(() => setup(poison, maxAttempts), RangeError);
  }
});
