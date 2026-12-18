/**
 * The fake fulfilment service: idempotency, order checks, capacity,
 * outages and business rules.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { mulberry32, SimClock } from '../../src/clock.js';
import { Downstream } from '../../src/downstream.js';
import { BusinessError, DownstreamUnavailableError } from '../../src/errors.js';

const req = (orderId, seq, key = `${orderId}-${seq}`, o = {}) => ({ orderId, seq, type: ['', 'OrderCreated', 'OrderPaid', 'OrderShipped'][seq], warehouse: 'w-0', items: [{ sku: 'a', quantity: 1 }], idempotencyKey: key, ...o });

function call(clock, d, r) {
  let out;
  d.call(r, (err, res) => (out = err ?? res));
  clock.run();
  return out;
}

describe('Downstream', () => {
  it('applies a duplicate once (idempotency key) and counts it', () => {
    const clock = new SimClock();
    const d = new Downstream({ clock, rand: mulberry32(1) });
    call(clock, d, req('ord-1', 1));
    assert.deepEqual(call(clock, d, req('ord-1', 1)), { duplicate: true });
    assert.equal(d.stats.duplicates, 1);
    assert.equal(d.stats.effects, 1);
  });

  it('without idempotency a replay ships twice', () => {
    const clock = new SimClock();
    const d = new Downstream({ clock, rand: mulberry32(1), idempotent: false });
    for (const s of [1, 2, 3, 3]) call(clock, d, req('ord-1', s));
    assert.equal(d.stats.doubleShipments, 1);
    assert.equal(d.order('ord-1').shipments, 2);
  });

  it('detects events applied out of order and a late event moving an order backwards', () => {
    const clock = new SimClock();
    const d = new Downstream({ clock, rand: mulberry32(1) });
    for (const s of [2, 3, 1]) call(clock, d, req('ord-1', s));
    assert.equal(d.stats.outOfOrder, 2);
    assert.equal(d.stats.staleOverwrites, 1);
    assert.equal(d.order('ord-1').status, 'CREATED');
    assert.equal(d.wrongFinalStatus(), 1);
  });

  it('answers 503 when down, for one warehouse, or over capacity', () => {
    const clock = new SimClock();
    const d = new Downstream({ clock, rand: mulberry32(1), capacityPerSec: 20 });
    d.setWarehouseDown('w-3', true);
    assert.ok(call(clock, d, req('ord-1', 1, 'k1', { warehouse: 'w-3' })) instanceof DownstreamUnavailableError);
    assert.deepEqual(call(clock, d, req('ord-2', 1)), { duplicate: false });
    d.setDown(true);
    assert.ok(call(clock, d, req('ord-3', 1)) instanceof DownstreamUnavailableError);
    d.setDown(false);
    const results = [];
    clock.run(1_000);
    for (let i = 0; i < 5; i++) d.call(req(`ord-c${i}`, 1), (err) => results.push(err?.code ?? 'ok'));
    clock.run();
    assert.deepEqual(results.filter((x) => x === 'OVERLOADED').length, 3, '2 per 100 ms slot at 20/s');
  });

  it('rejects an out-of-stock order and every later event of it', () => {
    const clock = new SimClock();
    const d = new Downstream({ clock, rand: mulberry32(1) });
    const e = call(clock, d, req('ord-1', 1, 'k1', { items: [{ sku: 'sku-oos', quantity: 1 }] }));
    assert.ok(e instanceof BusinessError && e.code === 'OUT_OF_STOCK');
    assert.equal(call(clock, d, req('ord-1', 2)).code, 'ORDER_REJECTED');
    assert.equal(d.order('ord-1').status, 'REJECTED');
  });
});
