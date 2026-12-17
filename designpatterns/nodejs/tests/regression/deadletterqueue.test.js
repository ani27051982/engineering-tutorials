// Regression: fixtures/regression/deadletterqueue.json (operation scripts).
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import { DeadLetterQueue, RetryingConsumer, WorkQueue } from '../../microservices/deadletterqueue/dead-letter-queue.js';

const fixture = loadFixture('deadletterqueue');

const toJson = (d) => (d === null ? null : { id: d.messageId, outcome: d.outcome, attempt: d.attempt });

function run(maxAttempts, ops) {
  const queue = new WorkQueue();
  const dlq = new DeadLetterQueue();
  let fixed = false;
  const consumer = new RetryingConsumer(queue, dlq, (message) => {
    if (message.body.startsWith('poison') && !fixed) throw new Error(`cannot process ${message.body}`);
    if (message.body.startsWith('flaky:') && message.attempts <= Number(message.body.split(':')[1])) {
      throw new Error('temporary failure');
    }
  }, maxAttempts);
  const table = {
    publish: (id, body) => { queue.publish(id, body); return null; },
    process: () => toJson(consumer.processNext()),
    drain: () => consumer.drain().map(toJson),
    dead_letters: () => dlq.entries()
      .map((d) => ({ id: d.messageId, body: d.body, reason: d.reason, attempts: d.attempts })),
    deploy_fix: () => { fixed = true; return null; },
    redrive: () => dlq.redrive(queue),
    depth: () => queue.depth(),
    processed: () => consumer.acked(),
  };
  return ops.map(([op, ...args]) => {
    try {
      return table[op](...args);
    } catch {
      return ERROR;
    }
  });
}

for (const maxAttempts of fixture.invalid_max_attempts) {
  test(`deadletterqueue: max_attempts ${maxAttempts} is rejected`, () => {
    assert.throws(() => new RetryingConsumer(new WorkQueue(), new DeadLetterQueue(), () => {}, maxAttempts), RangeError);
  });
}

for (const c of fixture.cases) {
  test(`deadletterqueue: ${c.name}`, () => {
    assert.deepEqual(run(c.max_attempts, c.ops), c.expected);
  });
}
