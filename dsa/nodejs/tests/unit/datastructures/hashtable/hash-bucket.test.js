// Unit tests for datastructures/hashtable/hash-bucket: bucket function and load-factor rule.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  INITIAL_HASH_TABLE_CAPACITY,
  checkIntegerKey,
  exceedsMaxLoad,
  hashBucketIndex,
} from '../../../../datastructures/hashtable/hash-bucket.js';

describe('hash bucket helpers', () => {
  it('initial capacity is 8', () => {
    assert.equal(INITIAL_HASH_TABLE_CAPACITY, 8);
  });

  it('bucket index is the floored modulo, always in [0, capacity)', () => {
    assert.equal(hashBucketIndex(0, 8), 0);
    assert.equal(hashBucketIndex(17, 8), 1);
    assert.equal(hashBucketIndex(-1, 8), 7);
    assert.equal(hashBucketIndex(-8, 8), 0);
    assert.equal(hashBucketIndex(-9, 8), 7);
    for (const key of [1, 9, 17, -7]) assert.equal(hashBucketIndex(key, 8), 1);
  });

  it('max load factor 3/4 is compared in integers', () => {
    assert.equal(exceedsMaxLoad(6, 8), false); // exactly 3/4 is allowed
    assert.equal(exceedsMaxLoad(7, 8), true);
    assert.equal(exceedsMaxLoad(12, 16), false);
    assert.equal(exceedsMaxLoad(13, 16), true);
  });

  it('only integer keys are accepted', () => {
    checkIntegerKey(-5);
    for (const bad of [1.5, '1', NaN, Infinity, 2 ** 60]) assert.throws(() => checkIntegerKey(bad), RangeError);
  });
});
