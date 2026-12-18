/**
 * The capacity plan: it scales linearly where it should, and shows the
 * one number that does not (pub/sub broadcast grows with fleet x traffic).
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { capacityPlan } from '../../src/capacity.js';

describe('capacity plan', () => {
  it('1x: 37,037 req/s at the peak on 155 instances (233 zone-safe) and 3 store shards', () => {
    const [one] = capacityPlan().at;
    assert.equal(one.peakRps, 37_037);
    assert.equal(one.instances, 155);
    assert.equal(one.instancesZoneSafe, 233);
    assert.equal(one.shards, 3);
  });

  it('broadcast fan-out grows with the square of the scale; targeted delivery linearly', () => {
    const [one, ten, hundred] = capacityPlan().at;
    assert.ok(ten.broadcastDeliveriesPerSec / one.broadcastDeliveriesPerSec > 95);
    assert.ok(hundred.broadcastDeliveriesPerSec / one.broadcastDeliveriesPerSec > 9500);
    assert.ok(Math.abs(hundred.targetedDeliveriesPerSec / one.targetedDeliveriesPerSec - 100) < 1);
  });
});
