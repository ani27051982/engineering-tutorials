/**
 * Unit tests for the load-test simulations on small workloads: they are
 * deterministic, and each design change moves its number the right way.
 * The full-size runs are checked against golden files in
 * tests/regression/golden.test.js.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { scaleEstimate } from '../../src/capacity.js';
import { mulberry32 } from '../../src/errors.js';
import {
  DELIVERY_CONFIGS, DELIVERY_WORKLOAD, TRANSCODE_CONFIGS, TRANSCODE_WORKLOAD, VIEWS_CONFIGS, VIEWS_WORKLOAD,
  simulateDelivery, simulateTranscode, simulateViews, zipfSampler,
} from '../../src/simulation.js';

const smallTranscode = { ...TRANSCODE_WORKLOAD, durationSec: 120, workers: 500 };
const smallDelivery = { ...DELIVERY_WORKLOAD, durationSec: 60, warmupSec: 20, viralAtSec: 40, sessionsPerSec: 30, viralBurst: 400 };
const smallViews = { ...VIEWS_WORKLOAD, eventsPerSec: 4000, durationSec: 15, snapshotAtMs: 12_000 };

describe('zipfSampler', () => {
  it('rank 0 is the most popular and the sampler is seeded', () => {
    const counts = new Array(100).fill(0);
    const next = zipfSampler(100, 1.1, mulberry32(1));
    for (let i = 0; i < 20_000; i++) counts[next()]++;
    assert.ok(counts[0] > counts[1] && counts[1] > counts[10] && counts[10] > counts[90]);
    const a = zipfSampler(100, 1.1, mulberry32(5));
    const b = zipfSampler(100, 1.1, mulberry32(5));
    assert.deepEqual(Array.from({ length: 50 }, a), Array.from({ length: 50 }, b));
  });
});

describe('simulateTranscode', () => {
  const [whole, chunkedFifo, chunkedPriority] = TRANSCODE_CONFIGS.map((c) => simulateTranscode(c, smallTranscode));

  it('is deterministic', () => {
    assert.deepEqual(simulateTranscode(TRANSCODE_CONFIGS[2], smallTranscode), chunkedPriority);
  });

  it('every upload ends ready or failed despite crashing and failing workers', () => {
    for (const r of [whole, chunkedFifo, chunkedPriority]) {
      assert.equal(r.ready + r.failed, r.videos);
      assert.ok(r.leaseExpiries > 0, 'crashed workers were detected by lease expiry');
      assert.ok(r.failedAttempts > 0);
    }
    assert.ok(chunkedFifo.staleRejected > 0, 'paused workers came back and were fenced');
  });

  it('chunking cuts the tail; priority classes cut the wait of short and popular uploads', () => {
    assert.ok(chunkedFifo.readyS.p99 < whole.readyS.p99 / 4, `${chunkedFifo.readyS.p99} vs ${whole.readyS.p99}`);
    assert.ok(chunkedPriority.shortReadyP50S < chunkedFifo.shortReadyP50S);
    assert.ok(chunkedPriority.popularReadyP50S < chunkedFifo.popularReadyP50S);
  });
});

describe('simulateDelivery', () => {
  const results = DELIVERY_CONFIGS.map((c) => simulateDelivery(c, smallDelivery));
  const [flat, tiered, collapsed] = results;

  it('is deterministic', () => {
    assert.deepEqual(simulateDelivery(DELIVERY_CONFIGS[2], smallDelivery), collapsed);
  });

  it('tiers offload the origin and collapsing tames the viral cache-fill storm', () => {
    assert.ok(tiered.offloadPct > flat.offloadPct + 20);
    assert.ok(tiered.originGB < flat.originGB);
    assert.ok(collapsed.viralOriginFetches < tiered.viralOriginFetches);
    assert.ok(collapsed.originRefused <= tiered.originRefused && tiered.originRefused < flat.originRefused);
    assert.ok(flat.errors > collapsed.errors);
    assert.equal(flat.hitRatioPct.shield, null, 'no shield in the flat design');
  });
});

describe('simulateViews', () => {
  const [one, hot] = VIEWS_CONFIGS.map((c) => simulateViews(c, smallViews));

  it('dedupes, and hot-key fan-out spreads the viral video over more nodes', () => {
    assert.equal(one.counted, hot.counted, 'fan-out changes where writes go, not what is counted');
    assert.ok(one.duplicateEvents > 0 && one.repeat > 0 && one.tooShort > 0);
    assert.ok(hot.busiestNodeWritesPerSec < one.busiestNodeWritesPerSec * 0.7);
    assert.equal(one.viralFanout, 1);
    assert.equal(hot.viralFanout, 16);
  });

  it('the displayed count lags the exact count until the next aggregation', () => {
    const s = hot.viralAtSnapshot;
    assert.ok(s.displayed < s.exact);
    assert.equal(s.exactReadCost, 16, 'an exact read touches every sub-counter');
    assert.ok(hot.lagS.p99 <= smallViews.aggregateEveryMs / 1000);
  });
});

describe('scaleEstimate', () => {
  it('grows linearly with the factor', () => {
    const [x1, x10] = [1, 10].map((factor) => scaleEstimate({ factor }));
    assert.equal(x1.uploadHoursPerDay, 720_000);
    assert.equal(x10.uploadHoursPerDay, 7_200_000);
    assert.ok(Math.abs(x10.egressTbpsAvg / x1.egressTbpsAvg - 10) < 0.05, 'egress grows with viewers (rounded figures)');
    assert.ok(x1.storageGbPerHourByRendition['1080p'] > x1.storageGbPerHourByRendition['240p'] * 9);
    assert.ok(x1.originEgressTbpsPeak < x1.egressTbpsPeak / 100, 'the CDN tiers carry almost everything');
  });
});
