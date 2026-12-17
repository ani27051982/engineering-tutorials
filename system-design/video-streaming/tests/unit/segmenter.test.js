/**
 * Unit tests for segmenter.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { VideoError, fnv1a, hash32 } from '../../src/errors.js';
import { COMPLEXITY_SPAN, MIN_COMPLEXITY, complexity, encodeSegments, segmentBytes, segmentTimeline } from '../../src/segmenter.js';

const status = (code) => (err) => err instanceof VideoError && err.status === code;

describe('segmentTimeline', () => {
  it('cuts fixed-duration segments with a shorter last one', () => {
    assert.deepEqual(segmentTimeline(10_000, 4000, 2000), [
      { index: 0, startMs: 0, durationMs: 4000 }, { index: 1, startMs: 4000, durationMs: 4000 }, { index: 2, startMs: 8000, durationMs: 2000 },
    ]);
    assert.equal(segmentTimeline(12_000).length, 3);
    assert.deepEqual(segmentTimeline(500).map((s) => s.durationMs), [500]);
  });

  it('requires segments to be whole GOPs so every segment starts on a keyframe', () => {
    assert.throws(() => segmentTimeline(10_000, 5000, 2000), status(400));
    assert.doesNotThrow(() => segmentTimeline(10_000, 6000, 2000));
  });

  it('rejects non-positive or fractional values', () => {
    for (const args of [[0], [-1], [1.5], [1000, 0], [1000, 4000, 0]]) assert.throws(() => segmentTimeline(...args), status(400));
  });
});

describe('simulated encoder', () => {
  it('complexity is deterministic, rendition-independent and within its range', () => {
    const values = Array.from({ length: 200 }, (_, i) => complexity('v1', i));
    assert.equal(complexity('v1', 3), complexity('v1', 3));
    assert.ok(values.every((v) => v >= MIN_COMPLEXITY && v < MIN_COMPLEXITY + COMPLEXITY_SPAN));
    assert.ok(Math.max(...values) - Math.min(...values) > 0.6, 'spread over most of the range');
  });

  it('sizes segments as bitrate x duration x complexity', () => {
    const [a, b] = encodeSegments('v9', { totalKbps: 1000 }, segmentTimeline(6000, 4000, 2000));
    assert.equal(a.bytes, Math.round(500_000 * complexity('v9', 0)));
    assert.equal(b.durationMs, 2000);
    assert.equal(b.bytes, Math.round(250_000 * complexity('v9', 1)));
  });

  it('segment bytes are reproducible and start with a readable header', () => {
    const one = segmentBytes('v1', '240p', 2, 4096);
    assert.equal(one.length, 4096);
    assert.deepEqual(one, segmentBytes('v1', '240p', 2, 4096));
    assert.notDeepEqual(one, segmentBytes('v1', '240p', 3, 4096));
    assert.ok(one.toString('latin1').startsWith('SEGMENT v1/240p/2\n'));
    assert.equal(segmentBytes('v1', '240p', 2, 5).toString(), 'SEGME');
  });

  it('hash32 spreads neighbouring inputs where plain FNV-1a does not', () => {
    // As fractions of 2^32: FNV-1a keeps "v1#0".."v1#4" within 0.03 of
    // each other; with the finaliser they cover most of [0, 1).
    const spread = (f) => {
      const xs = [0, 1, 2, 3, 4].map((i) => f(`v1#${i}`) / 2 ** 32);
      return Math.max(...xs) - Math.min(...xs);
    };
    assert.ok(spread(fnv1a) < 0.05);
    assert.ok(spread(hash32) > 0.5);
  });
});
