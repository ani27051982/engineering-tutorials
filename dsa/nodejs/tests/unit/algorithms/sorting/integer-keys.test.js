// Unit tests for algorithms/sorting/integer-keys (shared by counting, radix and bucket sort).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { identityKey, integerKeys } from '../../../../algorithms/sorting/integer-keys.js';

describe('integerKeys', () => {
  it('returns the keys and their range', () => {
    assert.deepEqual(integerKeys([3, -2, 9], identityKey, 'test'), { keys: [3, -2, 9], min: -2, max: 9 });
    assert.deepEqual(integerKeys([[4, 'a']], (r) => r[0], 'test'), { keys: [4], min: 4, max: 4 });
  });
  it('names the sort in the TypeError for a non-integer or unsafe key', () => {
    assert.throws(() => integerKeys([1, 1.5], identityKey, 'mySort'), /mySort/);
    assert.throws(() => integerKeys([2 ** 60], identityKey, 'mySort'), TypeError);
  });
});
