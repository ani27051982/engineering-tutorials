// Unit tests: microservices/saga
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Saga, SagaStatus } from '../../microservices/saga/saga.js';

function step(name, { fail = false, failUndo = false } = {}) {
  return {
    name,
    action: async (ctx) => {
      if (fail) throw new Error(`${name} failed`);
      ctx.done.push(name);
    },
    compensate: (ctx) => {
      if (failUndo) throw new Error(`${name} undo failed`);
      ctx.undone.push(name);
    },
  };
}
const ctx = () => ({ done: [], undone: [] });

test('all steps succeed', async () => {
  const c = ctx();
  const result = await new Saga([step('a'), step('b')]).run(c);
  assert.equal(result.status, SagaStatus.COMPLETED);
  assert.deepEqual(result.log, ['do:a', 'do:b']);
  assert.deepEqual(c.undone, []);
});

test('failure compensates completed steps newest first', async () => {
  const c = ctx();
  const result = await new Saga([step('a'), step('b'), step('c', { fail: true }), step('d')]).run(c);
  assert.equal(result.status, SagaStatus.COMPENSATED);
  assert.deepEqual(result.log, ['do:a', 'do:b', 'fail:c', 'undo:b', 'undo:a']);
  assert.deepEqual(c.undone, ['b', 'a']);
  assert.equal(result.error.message, 'c failed');
  assert.deepEqual(c.done, ['a', 'b'], 'step d never ran');
});

test('a failing compensation is logged and the rest still run', async () => {
  const c = ctx();
  const result = await new Saga([step('a'), step('b', { failUndo: true }), step('c', { fail: true })]).run(c);
  assert.equal(result.status, SagaStatus.COMPENSATION_FAILED);
  assert.deepEqual(result.log, ['do:a', 'do:b', 'fail:c', 'undo-failed:b', 'undo:a']);
});

test('empty saga completes', async () => {
  assert.deepEqual(await new Saga([]).run({}), { status: 'COMPLETED', log: [] });
});

test('steps are validated', () => {
  assert.throws(() => new Saga([{ name: 'x', action() {} }]), TypeError);
  assert.throws(() => new Saga([step('x'), step('x')]), /duplicate/);
});
