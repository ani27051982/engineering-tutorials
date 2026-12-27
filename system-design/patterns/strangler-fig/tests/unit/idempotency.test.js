/**
 * The bounded memory of Idempotency-Key answers.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { HttpError, response } from '../../src/errors.js';
import { IdempotencyKeys } from '../../src/idempotency.js';
import { orderBody, send, stack } from '../helpers.js';

const setup = (o = {}) => {
  const clock = { t: 0, now: () => clock.t };
  const keys = new IdempotencyKeys({ timers: clock, ...o });
  let n = 0;
  const post = (key, input = { a: 1 }, headers = {}) => keys.once({ 'idempotency-key': key, ...headers }, input, () => response(201, { id: ++n }));
  return { clock, keys, post, created: () => n };
};

describe('IdempotencyKeys', () => {
  it('without a key every request creates', () => {
    const { keys } = setup();
    let n = 0;
    for (let i = 0; i < 3; i++) keys.once({}, {}, () => response(201, { id: ++n }));
    assert.equal(n, 3);
    assert.equal(keys.answers.size, 0);
  });
  it('a stored answer is a copy: changing one answer does not change the next', () => {
    const { post } = setup();
    post('k').body.id = 99;
    assert.equal(post('k').body.id, 1);
  });
  it('a failure is not stored, so the same key can be tried again', () => {
    const { keys, post } = setup();
    assert.throws(() => keys.once({ 'idempotency-key': 'k' }, { a: 1 }, () => { throw new HttpError(503, 'read-only'); }), /read-only/);
    assert.equal(post('k').body.id, 1);
  });
  it('is bounded: the oldest key goes first, and every key after its time', () => {
    const { clock, keys, post, created } = setup({ maxKeys: 3, ttlMs: 1000 });
    for (const k of ['a', 'b', 'c', 'd']) post(k);
    assert.equal(keys.answers.size, 3);
    post('d');
    assert.equal(created(), 4, 'd is remembered');
    post('a');
    assert.equal(created(), 5, 'a was forgotten');
    clock.t = 1000;
    post('d');
    assert.equal(created(), 6, 'd is too old');
    assert.equal(keys.answers.size, 3);
  });
  it('a dry run neither uses up a key nor is compared for a repeat', async () => {
    const s = await stack({ orders_create: { mode: 'shadow' } });
    const post = (i) => s.timers.settle(async () => {
      const r = await s.facade.handle(send('POST', '/orders', orderBody(i), { 'idempotency-key': 'k' }));
      await r.meta.mirror;
      return r;
    });
    assert.equal((await post(1)).status, 201);
    assert.equal((await post(1)).status, 201);
    assert.equal((await post(2)).status, 422);
    assert.equal(s.world.orders.keys.answers.size, 0);
    const st = s.shadower.statsOf('orders_create');
    assert.deepEqual([st.mirrored, st.match, st.mismatch], [1, 1, 0]);
  });
});
