/**
 * Unit tests for range.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { contentRange, parseRange } from '../../src/range.js';

describe('parseRange', () => {
  it('parses the three single-range forms', () => {
    assert.deepEqual(parseRange('bytes=0-499', 1000), { start: 0, end: 499 });
    assert.deepEqual(parseRange('bytes=500-', 1000), { start: 500, end: 999 });
    assert.deepEqual(parseRange('bytes=-200', 1000), { start: 800, end: 999 });
  });

  it('clamps the end and an oversized suffix to the object', () => {
    assert.deepEqual(parseRange('bytes=900-5000', 1000), { start: 900, end: 999 });
    assert.deepEqual(parseRange('bytes=-5000', 1000), { start: 0, end: 999 });
    assert.deepEqual(parseRange('bytes=999-999', 1000), { start: 999, end: 999 });
  });

  it('is unsatisfiable when the start is past the end or the suffix is empty', () => {
    assert.deepEqual(parseRange('bytes=1000-', 1000), { unsatisfiable: true });
    assert.deepEqual(parseRange('bytes=-0', 1000), { unsatisfiable: true });
    assert.deepEqual(parseRange('bytes=0-', 0), { unsatisfiable: true });
  });

  it('ignores what it does not support or cannot parse', () => {
    for (const h of [undefined, '', 'items=0-1', 'bytes=1-2,4-5', 'bytes=5-1', 'bytes=-', 'bytes=a-b', 'bytes=1.5-3']) {
      assert.equal(parseRange(h, 1000), null, String(h));
    }
  });

  it('accepts optional whitespace and any case in the unit', () => {
    assert.deepEqual(parseRange(' Bytes = 0-9 ', 100), { start: 0, end: 9 });
  });
});

describe('contentRange', () => {
  it('formats satisfied and unsatisfiable ranges', () => {
    assert.equal(contentRange({ start: 0, end: 9 }, 100), 'bytes 0-9/100');
    assert.equal(contentRange(null, 100), 'bytes */100');
  });
});
