// Unit tests: microservices/idempotentconsumer
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  ConsumerTransaction, IdempotentMessageConsumer, Message, RecordFirstConsumer,
} from '../../microservices/idempotentconsumer/idempotent-consumer.js';

/** Body "<account>:<amount>" adds the amount to the account. */
const credit = (message, tx) => {
  const [account, amount] = message.body.split(':');
  tx.put(account, tx.get(account) + Number(amount));
};

function setup(retentionMs = 1000) {
  const clock = { now: 0 };
  return { clock, consumer: new IdempotentMessageConsumer(credit, () => clock.now, retentionMs) };
}

test('a duplicate delivery is skipped and counted', () => {
  const { consumer } = setup();
  assert.equal(consumer.handle(new Message('m1', 'a:500')), true);
  assert.equal(consumer.handle(new Message('m1', 'a:500')), false);
  assert.equal(consumer.value('a'), 500);
  assert.equal(consumer.duplicates(), 1);
  assert.equal(consumer.remembered(), 1);
});

test('a transaction reads its own writes and the committed state', () => {
  const committed = new Map([['a', 7]]);
  const tx = new ConsumerTransaction(committed);
  assert.equal(tx.get('a'), 7);
  assert.equal(tx.get('b'), 0);
  tx.put('a', 9);
  assert.equal(tx.get('a'), 9);
  assert.equal(committed.get('a'), 7);
  assert.deepEqual(tx.writes(), new Map([['a', 9]]));
});

test('a failure rolls the writes back and does not record the id', () => {
  let fail = true;
  const consumer = new IdempotentMessageConsumer((m, tx) => {
    credit(m, tx);
    if (fail) throw new Error('boom');
  }, () => 0, 1000);
  assert.throws(() => consumer.handle(new Message('m1', 'a:5')), /boom/);
  assert.equal(consumer.value('a'), 0);
  assert.equal(consumer.remembered(), 0);
  fail = false;
  assert.equal(consumer.handle(new Message('m1', 'a:5')), true);
  assert.equal(consumer.value('a'), 5);
});

test('ids expire exactly at the retention window', () => {
  const { clock, consumer } = setup(1000);
  consumer.handle(new Message('m1', 'a:1'));
  clock.now = 999;
  assert.equal(consumer.handle(new Message('m1', 'a:1')), false);
  clock.now = 1000;
  assert.equal(consumer.remembered(), 0);
  assert.equal(consumer.handle(new Message('m1', 'a:1')), true);
  assert.equal(consumer.value('a'), 2);
});

test('a duplicate does not refresh the remembered time', () => {
  const { clock, consumer } = setup(100);
  consumer.handle(new Message('m1', 'a:1'));
  clock.now = 90;
  consumer.handle(new Message('m1', 'a:1'));
  clock.now = 100;
  assert.equal(consumer.remembered(), 0);
});

test('expiry keeps fresh ids', () => {
  const { clock, consumer } = setup(100);
  consumer.handle(new Message('m1', 'a:1'));
  clock.now = 50;
  consumer.handle(new Message('m2', 'a:1'));
  clock.now = 100;
  assert.equal(consumer.remembered(), 1);
  assert.equal(consumer.handle(new Message('m2', 'a:1')), false);
});

test('retention must be positive', () => {
  for (const retention of [0, -1]) {
    assert.throws(() => new IdempotentMessageConsumer(credit, () => 0, retention), RangeError);
  }
});

test('the record-first consumer loses the effect of a failed first delivery', () => {
  let fail = true;
  const buggy = new RecordFirstConsumer((m, tx) => {
    if (fail) throw new Error('boom');
    credit(m, tx);
  });
  assert.throws(() => buggy.handle(new Message('m1', 'a:5')));
  fail = false;
  assert.equal(buggy.handle(new Message('m1', 'a:5')), false);
  assert.equal(buggy.value('a'), 0);
});
