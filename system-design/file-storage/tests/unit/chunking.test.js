/**
 * Unit tests for chunking.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { BYTE_TABLE, RollingHash, WINDOW, cdcChunks, fixedChunks, split, windowHash } from '../../src/chunking.js';
import { randomBytes } from '../../src/errors.js';

/** Spans must tile the data: contiguous, no gaps, no overlap, nothing empty. */
function assertTiles(spans, length) {
  let next = 0;
  for (const { offset, length: n } of spans) {
    assert.equal(offset, next);
    assert.ok(n > 0);
    next += n;
  }
  assert.equal(next, length);
}

describe('fixedChunks', () => {
  it('cuts every `size` bytes with a short last block', () => {
    assert.deepEqual(fixedChunks(new Uint8Array(10), 4), [{ offset: 0, length: 4 }, { offset: 4, length: 4 }, { offset: 8, length: 2 }]);
  });

  it('gives no blocks for an empty file and one for an exact fit', () => {
    assert.deepEqual(fixedChunks(new Uint8Array(0), 4), []);
    assert.deepEqual(fixedChunks(new Uint8Array(4), 4), [{ offset: 0, length: 4 }]);
  });

  it('rejects sizes that are not positive integers', () => {
    for (const size of [0, -1, 1.5, NaN]) assert.throws(() => fixedChunks(new Uint8Array(4), size), RangeError);
  });
});

describe('RollingHash', () => {
  it('equals the hash computed from scratch over the last WINDOW bytes', () => {
    const data = randomBytes(500, 3);
    const h = new RollingHash();
    for (let i = 0; i < data.length; i++) {
      const value = h.push(data[i]);
      const start = Math.max(0, i + 1 - WINDOW);
      assert.equal(value, windowHash(data.subarray(start, i + 1)), `byte ${i}`);
    }
  });

  it('depends only on the window, not on what came before it', () => {
    const tail = randomBytes(WINDOW, 4);
    const a = new RollingHash();
    const b = new RollingHash();
    for (const byte of randomBytes(100, 5)) a.push(byte);
    for (const byte of randomBytes(37, 6)) b.push(byte);
    for (const byte of tail) {
      a.push(byte);
      b.push(byte);
    }
    assert.equal(a.value, b.value);
  });

  it('uses a byte table of 256 distinct 32-bit values', () => {
    assert.equal(BYTE_TABLE.length, 256);
    assert.equal(new Set(BYTE_TABLE).size, 256);
  });
});

describe('cdcChunks', () => {
  const opts = { minSize: 256, avgSize: 1024, maxSize: 4096 };

  it('tiles the data and respects min and max sizes', () => {
    const data = randomBytes(100_000, 8);
    const spans = cdcChunks(data, opts);
    assertTiles(spans, data.length);
    // Every block but the last is between min and max.
    for (const s of spans.slice(0, -1)) assert.ok(s.length >= 256 && s.length <= 4096, `${s.length}`);
  });

  it('produces blocks of about minSize + avgSize on random data', () => {
    const data = randomBytes(400_000, 9);
    const mean = data.length / cdcChunks(data, opts).length;
    assert.ok(mean > 900 && mean < 1700, `mean ${mean}`);
  });

  it('finds the same boundaries after an insert near the start', () => {
    const data = randomBytes(50_000, 10);
    const edited = Buffer.concat([data.subarray(0, 50), Buffer.from('inserted'), data.subarray(50)]);
    const ends = (d, shift) => new Set(cdcChunks(d, opts).map((s) => s.offset + s.length - shift));
    const before = ends(data, 0);
    const after = ends(edited, 8);
    const kept = [...before].filter((e) => after.has(e)).length;
    assert.ok(kept >= before.size - 1, `kept ${kept} of ${before.size}`);
  });

  it('falls back to maxSize on data with no boundary (all zeros)', () => {
    const spans = cdcChunks(new Uint8Array(10_000), opts);
    assert.deepEqual(spans.map((s) => s.length), [4096, 4096, 1808]);
  });

  it('handles empty and tiny inputs', () => {
    assert.deepEqual(cdcChunks(new Uint8Array(0), opts), []);
    assert.deepEqual(cdcChunks(new Uint8Array(3), opts), [{ offset: 0, length: 3 }]);
  });

  it('validates its options', () => {
    assert.throws(() => cdcChunks(new Uint8Array(1), { avgSize: 1000 }), RangeError);
    assert.throws(() => cdcChunks(new Uint8Array(1), { minSize: 0 }), RangeError);
    assert.throws(() => cdcChunks(new Uint8Array(1), { minSize: 10, maxSize: 5 }), RangeError);
  });
});

describe('split', () => {
  it('returns block bytes that concatenate back to the input', () => {
    const data = randomBytes(30_000, 12);
    for (const options of [{ mode: 'fixed', size: 4096 }, { mode: 'cdc', minSize: 512, avgSize: 2048, maxSize: 8192 }]) {
      assert.ok(Buffer.concat(split(data, options)).equals(data));
    }
  });

  it('works on a view into a larger buffer', () => {
    const big = randomBytes(10_000, 13);
    const view = big.subarray(1000, 6000);
    assert.ok(Buffer.concat(split(view, { mode: 'fixed', size: 1000 })).equals(view));
  });
});
