// Unit tests for algorithms/bitmanipulation/poweroftwo.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { isPowerOfTwo } from '../../../../../algorithms/bitmanipulation/poweroftwo/power-of-two.js';

describe('isPowerOfTwo', () => {
  it('accepts every power of two up to 2^30', () => {
    for (let k = 0; k <= 30; k += 1) assert.equal(isPowerOfTwo(2 ** k), true, `2^${k}`);
  });
  it('rejects 0, negatives and non-powers', () => {
    for (const n of [0, -1, -2, -(2 ** 31), 3, 6, 12, 2 ** 31 - 1]) assert.equal(isPowerOfTwo(n), false, String(n));
  });
});
