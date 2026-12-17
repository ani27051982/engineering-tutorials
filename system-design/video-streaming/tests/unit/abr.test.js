/**
 * Unit tests for abr.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { AbrController, ThroughputEstimator, simulateSession } from '../../src/abr.js';

const RUNGS = [{ name: 'low', bandwidth: 500_000 }, { name: 'mid', bandwidth: 1_500_000 }, { name: 'high', bandwidth: 4_000_000 }];
const withEstimate = (kbps, options = {}) => {
  const estimator = new ThroughputEstimator();
  estimator.sample(kbps);
  return new AbrController({ renditions: RUNGS, estimator, ...options });
};

describe('ThroughputEstimator', () => {
  it('has no estimate before the first sample, then seeds both averages with it', () => {
    const e = new ThroughputEstimator();
    assert.equal(e.estimate(), null);
    e.sample(2000);
    assert.equal(e.estimate(), 2000);
  });

  it('believes drops at once and rises slowly (min of fast and slow)', () => {
    const e = new ThroughputEstimator({ fastAlpha: 0.5, slowAlpha: 0.1 });
    e.sample(1000);
    e.sample(3000);
    assert.equal(e.fast, 2000);
    assert.equal(e.slow, 1200);
    assert.equal(e.estimate(), 1200);
    e.sample(100);
    assert.equal(e.estimate(), 1050);
  });

  it('rejects bad samples and alphas', () => {
    assert.throws(() => new ThroughputEstimator().sample(0), RangeError);
    assert.throws(() => new ThroughputEstimator().sample(Infinity), RangeError);
    assert.throws(() => new ThroughputEstimator({ fastAlpha: 0 }), RangeError);
  });
});

describe('AbrController', () => {
  it('starts at the lowest rung', () => {
    assert.equal(new AbrController({ renditions: RUNGS }).choose({ bufferMs: 0, current: null }), 0);
  });

  it('drops straight to the rung the estimate can carry', () => {
    assert.equal(withEstimate(1000).choose({ bufferMs: 20_000, current: 2 }), 0);
    assert.equal(withEstimate(2000).choose({ bufferMs: 20_000, current: 2 }), 1);
  });

  it('climbs one rung at a time and only with enough buffer', () => {
    const abr = withEstimate(10_000);
    assert.equal(abr.choose({ bufferMs: 20_000, current: 0 }), 1);
    assert.equal(abr.choose({ bufferMs: 9_999, current: 0 }), 0);
  });

  it('keeps the safety margin: 0.85 x 1,700 kbps does not reach 1,500,000 bps', () => {
    assert.equal(withEstimate(1700).choose({ bufferMs: 20_000, current: 1 }), 0);
    assert.equal(withEstimate(1800).choose({ bufferMs: 20_000, current: 1 }), 1);
  });

  it('panics to the lowest rung when the buffer is nearly empty', () => {
    assert.equal(withEstimate(10_000).choose({ bufferMs: 3_999, current: 2 }), 0);
  });

  it('needs at least one rendition', () => {
    assert.throws(() => new AbrController({ renditions: [] }), RangeError);
  });
});

describe('simulateSession', () => {
  const seg = (bytes) => ({ durationMs: 4000, bytes });
  const renditions = [
    { name: 'low', bandwidth: 400_000, segments: Array(6).fill(seg(200_000)) },
    { name: 'high', bandwidth: 2_000_000, segments: Array(6).fill(seg(1_000_000)) },
  ];

  it('starts after one segment and switches up on a fast network', () => {
    const { steps, totals } = simulateSession({ renditions, throughputKbps: [8000], abr: { upSwitchBufferMs: 0 } });
    assert.equal(steps[0].downloadMs, 200);
    assert.equal(totals.startupMs, 200);
    assert.equal(steps[1].rendition, 'high');
    assert.equal(totals.stallMs, 0);
  });

  it('stalls when even the lowest rung is too big for the network', () => {
    const { steps, totals } = simulateSession({ renditions: [renditions[0]], throughputKbps: [200] });
    assert.equal(steps[1].downloadMs, 8000);
    assert.equal(steps[1].stallMs, 4000);
    assert.equal(totals.stallMs, 5 * 4000);
  });

  it('idles instead of overfilling the buffer', () => {
    const { steps } = simulateSession({ renditions: [renditions[0]], throughputKbps: [100_000], maxBufferMs: 8000 });
    assert.ok(steps.every((s) => s.bufferAfterMs <= 8000));
  });
});
