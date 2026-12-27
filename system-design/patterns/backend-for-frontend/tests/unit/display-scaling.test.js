/**
 * Unit tests for the shared display library and the scaling helpers
 * (instance pool, hash ring, hot keys) and the capacity arithmetic.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { DEFAULTS, capacityTable, estimate } from '../../src/capacity.js';
import { VirtualScheduler } from '../../src/clock.js';
import { HashRing, HotKeyDetector, InstancePool, fnv1a32 } from '../../src/scaling.js';
import { decodeCursor, discountPercent, encodeCursor, formatMoney, priceView, truncate } from '../../src/shared/display.js';

describe('shared display library', () => {
  it('formats money and the discount with one rule for every BFF', () => {
    assert.equal(formatMoney(123456), '$1,234.56');
    assert.equal(formatMoney(5, 'EUR'), '€0.05');
    assert.equal(discountPercent(1000, 667), 33);
    assert.equal(discountPercent(1000, 665), 34, 'half up');
    assert.equal(discountPercent(1000, 1000), 0);
    assert.deepEqual(priceView({ amountCents: 750, listCents: 1000, currency: 'USD' }), { amount: '$7.50', was: '$10.00', discountPct: 25 });
  });

  it('truncates at a word boundary', () => {
    assert.equal(truncate('one two three four', 12), 'one two...');
    assert.equal(truncate('short', 12), 'short');
  });

  it('round-trips a cursor and refuses malformed ones', () => {
    assert.equal(decodeCursor(encodeCursor(40)), 40);
    assert.equal(decodeCursor(null), 0);
    assert.equal(decodeCursor('%%%'), null);
    assert.equal(decodeCursor(Buffer.from('{"o":"x"}').toString('base64url')), null);
    assert.equal(decodeCursor(Buffer.from('{"o":99999999}').toString('base64url')), null);
  });
});

describe('scaling helpers', () => {
  it('least outstanding picks the idle instance; a dead one is skipped after one retry', async () => {
    const pool = new InstancePool([{ id: 'a' }, { id: 'b' }]);
    pool.members[0].outstanding = 3;
    assert.equal(pool.pick().instance.id, 'b');
    pool.members[0].outstanding = 0;
    let first = null;
    const r = await pool.run(async (inst) => {
      if (!first) {
        first = inst.id;
        throw Object.assign(new Error('reset'), { instanceDown: true });
      }
      return inst.id;
    });
    const other = first === 'a' ? 'b' : 'a';
    assert.equal(r, other);
    assert.equal(pool.retried, 1);
    assert.equal(pool.members.find((m) => m.instance.id === first).up, false);
    assert.equal(pool.pick().instance.id, other);
    pool.setUp(first, true);
    pool.add({ id: 'c' });
    pool.members[0].outstanding = 1;
    pool.members[1].outstanding = 1;
    assert.equal(pool.pick().instance.id, 'c', 'a new instance takes traffic at once');
  });

  it('a non-idempotent failure is not retried on another instance', async () => {
    const pool = new InstancePool([{ id: 'a' }, { id: 'b' }]);
    await assert.rejects(pool.run(async () => {
      throw new Error('bad input');
    }), /bad input/);
    assert.equal(pool.retried, 0);
  });

  it('adding a shard to the ring moves about 1/N of the keys', () => {
    const ring = new HashRing(['a', 'b', 'c', 'd']);
    const keys = Array.from({ length: 5000 }, (_, i) => `k${i}`);
    const before = keys.map((k) => ring.nodeFor(k));
    ring.add('e');
    const moved = keys.filter((k, i) => ring.nodeFor(k) !== before[i]).length / keys.length;
    assert.ok(moved > 0.15 && moved < 0.25, `moved ${moved}`);
    assert.ok(keys.every((k, i) => ring.nodeFor(k) === before[i] || ring.nodeFor(k) === 'e'), 'keys move only to the new shard');
    ring.remove('e');
    assert.ok(keys.every((k, i) => ring.nodeFor(k) === before[i]));
    assert.equal(fnv1a32('a'), fnv1a32('a'));
  });

  it('flags keys above the share of the last full window as hot', async () => {
    const t = new VirtualScheduler();
    const d = new HotKeyDetector(t, { windowMs: 1000, share: 0.1, minReads: 10 });
    for (let i = 0; i < 100; i++) d.record(i < 30 ? 'hot' : `k${i}`);
    assert.equal(d.isHot('hot'), false, 'not until the window closes');
    await t.run(1000);
    assert.equal(d.isHot('hot'), true);
    assert.equal(d.isHot('k50'), false);
  });

  it('a key is not hot any more after a full window without reads', async () => {
    const t = new VirtualScheduler();
    const d = new HotKeyDetector(t, { windowMs: 1000, share: 0.1, minReads: 10 });
    for (let i = 0; i < 100; i++) d.record('hot');
    await t.run(1999);
    assert.equal(d.isHot('hot'), true, 'the last full window was busy');
    await t.run(2000);
    assert.equal(d.isHot('hot'), false, 'the last full window was silent');
    for (let i = 0; i < 100; i++) d.record('hot');
    await t.run(3_600_000);
    assert.equal(d.isHot('hot'), false, 'an hour later, asked for the first time');
  });
});

describe('capacity', () => {
  it('derives instances, calls and egress from the assumptions', () => {
    const e = estimate(DEFAULTS, 1);
    assert.equal(e.screensPerDay, 20e6 * (0.7 * 40 + 0.3 * 25));
    assert.equal(e.instances.mobile, Math.ceil((e.peakMobile * 4) / (4 * 1000 * 0.6)));
    assert.ok(e.downstreamCallsPerSecPeak.bffNaive > 5 * e.downstreamCallsPerSecPeak.bffFull);
    assert.ok(e.egressMBpsPeak.generic > 5 * e.egressMBpsPeak.bff);
    assert.deepEqual(capacityTable().at.map((x) => x.multiplier), [1, 10, 100]);
  });
});
