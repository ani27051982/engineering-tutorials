// Regression: fixtures/regression/idempotentconsumer.json (operation scripts).
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import { IdempotentMessageConsumer, Message } from '../../microservices/idempotentconsumer/idempotent-consumer.js';

function run(retentionMs, ops) {
  let now = 0;
  let failNext = false;
  const consumer = new IdempotentMessageConsumer((message, tx) => {
    const [account, amountText] = message.body.split(':');
    const amount = Number(amountText);
    if (amount <= 0) throw new RangeError('amount must be positive');
    tx.put(account, tx.get(account) + amount);
    if (failNext) {
      // Fails after writing, so a missing rollback would leak the write.
      failNext = false;
      throw new Error('handler failed');
    }
  }, () => now, retentionMs);
  const table = {
    handle: (id, body) => consumer.handle(new Message(id, body)),
    fail_next: () => { failNext = true; return null; },
    balance: (account) => consumer.value(account),
    advance: (ms) => { now += ms; return null; },
    remembered: () => consumer.remembered(),
    duplicates: () => consumer.duplicates(),
  };
  return ops.map(([op, ...args]) => {
    try {
      return table[op](...args);
    } catch {
      return ERROR;
    }
  });
}

for (const c of loadFixture('idempotentconsumer').cases) {
  test(`idempotentconsumer: ${c.name}`, () => {
    assert.deepEqual(run(c.retention_ms, c.ops), c.expected);
  });
}
