/**
 * The simulations on small workloads: deterministic, and the final designs
 * keep every invariant (no oversell, no double order, no open
 * authorization, no lost event).
 *
 * Author: Animesh Kumar Dubey
 */

import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { DAY, DAY_CONFIGS, FLASH, FLASH_CONFIGS, runDay, runFlash } from '../../src/simulation.js';

const smallDay = { ...DAY, durationSec: 120, tailSec: 200, brownout: { ...DAY.brownout, fromSec: 40, toSec: 80 } };
const smallFlash = { ...FLASH, units: 300, humans: 6000, bots: 60, durationSec: 300 };

describe('simulation', () => {
  it('a normal day is deterministic', () => {
    const a = runDay(DAY_CONFIGS[4].options, smallDay).row;
    const b = runDay(DAY_CONFIGS[4].options, smallDay).row;
    assert.deepEqual(a, b);
  });

  it('the final design keeps every invariant through a processor brownout', () => {
    const r = runDay(DAY_CONFIGS[4].options, smallDay).row;
    assert.ok(r.orders > 500);
    for (const k of ['doubleOrders', 'doubleCharged', 'oversold', 'leakedUnits', 'openAuths', 'lostEvents', 'shippedTwice', 'staleOrders']) assert.equal(r[k], 0, k);
    assert.ok(r.fallbacks > 0 && r.statusQueries > 0, 'the brownout was felt and handled');
  });

  it('the naive design breaks the invariants on the same shoppers', () => {
    const r = runDay(DAY_CONFIGS[0].options, smallDay).row;
    assert.ok(r.doubleOrders > 0 && r.openAuths > 0 && r.staleOrders > 0);
  });

  it('a flash sale behind buckets and a waiting room sells every unit once', () => {
    const r = runFlash(FLASH_CONFIGS[2], smallFlash);
    assert.equal(r.oversold, 0);
    assert.equal(r.unitsSold, 300);
    assert.equal(r.heldAtEnd, 0);
    assert.ok(r.botSharePct < 10, `bots got ${r.botSharePct}%`);
  });
});
