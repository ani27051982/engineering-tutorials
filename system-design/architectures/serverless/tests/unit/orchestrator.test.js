/**
 * The workflow engine: tasks, retries, catch and compensation, bounded
 * fan-out with a map state, and the checkout workflow of the shop.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { CHECKOUT, createServices, functionDefs, productId } from '../../src/functions.js';
import { Orchestrator } from '../../src/orchestrator.js';
import { fixedFn, simPlatform } from '../helpers.js';

const shop = () => {
  const w = simPlatform();
  const services = createServices({ clock: w.clock });
  w.platform.services = services;
  for (const d of functionDefs({ profile: 'sim', services })) w.platform.register(d);
  return { ...w, services, orch: new Orchestrator({ platform: w.platform, clock: w.clock }) };
};
const items = (n) => Array.from({ length: n }, (_, i) => ({ sku: productId(i + 1), qty: 1 }));

describe('orchestrator', () => {
  it('runs the checkout: validate, reserve every item in parallel, charge, notify', () => {
    const w = shop();
    const ex = w.orch.start(CHECKOUT, { orderId: 'ord-1', customerId: 'c', items: items(5) });
    w.run();
    const v = w.orch.view(ex);
    assert.equal(v.status, 'SUCCEEDED');
    assert.equal(v.invocations, 3 + 5);
    assert.equal(v.maxParallel, 5);
    assert.equal(v.transitions, 4 + 5, 'four states entered plus one per map item');
    assert.equal(w.services.provider.stats.charges, 1);
    assert.equal(w.services.stock.get(productId(1)), 999);
  });

  it('compensates when one item fails: reserved stock is released, nothing is charged', () => {
    const w = shop();
    const ex = w.orch.start(CHECKOUT, { orderId: 'ord-2', customerId: 'c', items: [...items(4), { sku: 'sold-out', qty: 1 }] });
    w.run();
    const v = w.orch.view(ex);
    assert.equal(v.status, 'FAILED');
    assert.ok(v.history.some((h) => h.type === 'CatchTaken'));
    for (let i = 1; i <= 4; i++) assert.equal(w.services.stock.get(productId(i)), 1000);
    assert.equal(w.services.provider.stats.charges, 0);
  });

  it('retries a failing task with backoff, then succeeds', () => {
    const w = shop();
    w.platform.setFault('charge', { errorRate: 1 });
    w.clock.after(1200, () => w.platform.setFault('charge', { errorRate: 0 }));
    const ex = w.orch.start(CHECKOUT, { orderId: 'ord-3', customerId: 'c', items: items(1) });
    w.run();
    const v = w.orch.view(ex);
    assert.equal(v.status, 'SUCCEEDED');
    assert.ok(v.retries >= 1);
  });

  it('bounds the fan-out with maxConcurrency', () => {
    const w = simPlatform();
    w.platform.register(fixedFn('item'));
    const orch = new Orchestrator({ platform: w.platform, clock: w.clock });
    const machine = { name: 'm', startAt: 'Each', states: { Each: { type: 'map', itemsKey: 'xs', fn: 'item', maxConcurrency: 3, end: true } } };
    const ex = orch.start(machine, { xs: [1, 2, 3, 4, 5, 6, 7] });
    w.run();
    assert.equal(orch.view(ex).status, 'SUCCEEDED');
    assert.equal(ex.maxParallel, 3);
    assert.equal(w.platform.stats('item').peakConcurrency, 3);
  });

  it('retries only the errors a retry policy names', () => {
    const w = simPlatform();
    w.platform.register(fixedFn('bad', { handler: () => {
      throw Object.assign(new Error('invalid'), { name: 'ValidationError' });
    } }));
    const orch = new Orchestrator({ platform: w.platform, clock: w.clock });
    const machine = { name: 'm', startAt: 'T', states: { T: { type: 'task', fn: 'bad', end: true, retry: { maxAttempts: 3, intervalMs: 100, retryOn: ['timeout'] } } } };
    const ex = orch.start(machine, {});
    w.run();
    assert.equal(orch.view(ex).status, 'FAILED');
    assert.equal(ex.invocations, 1);
  });
});
