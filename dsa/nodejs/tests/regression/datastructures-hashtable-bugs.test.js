// Named regression tests for the hash tables (contract section 4).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { ChainingHashTable } from '../../datastructures/hashtable/chaining-hash-table.js';
import { LinearProbingHashTable } from '../../datastructures/hashtable/linear-probing-hash-table.js';
import { hashBucketIndex } from '../../datastructures/hashtable/hash-bucket.js';

describe('DS hash tables: known bugs', () => {
  it('probing_remove_leaves_tombstone_not_empty', () => {
    // Broken version: remove() empties the slot, cutting the probe chain 1 -> 9 -> 17
    // (all three live in bucket 1 of 8), so 17 becomes unreachable.
    const table = new LinearProbingHashTable();
    table.put(1, 10);
    table.put(9, 90);
    table.put(17, 170);
    assert.equal(table.remove(9), true);
    assert.equal(table.get(17), 170);
    assert.equal(table.contains(17), true);
    assert.equal(table.put(17, 171), false, '17 must be found, not inserted twice');
    assert.equal(table.size(), 2);
  });

  it('probing_tombstones_count_toward_load_factor', () => {
    // Broken version: only live keys count, so put/remove churn fills every slot with
    // tombstones and a lookup of a missing key probes forever.
    const table = new LinearProbingHashTable();
    for (let key = 0; key < 1000; key += 1) {
      table.put(key, key);
      table.remove(key);
    }
    assert.equal(table.capacity(), 8, 'churn with one live key never needs more slots');
    assert.equal(table.contains(123456), false); // terminates
    assert.equal(table.isEmpty(), true);
  });

  it('hash_negative_keys_use_floored_modulo', () => {
    // Broken version: -1 % 8 === -1 in JavaScript, an index outside the bucket array.
    assert.equal(hashBucketIndex(-1, 8), 7);
    assert.equal(hashBucketIndex(-7, 8), 1);
    for (const table of [new ChainingHashTable(), new LinearProbingHashTable()]) {
      table.put(-1, 1);
      table.put(-7, 7);
      table.put(1, 100); // collides with -7
      assert.deepEqual(table.items(), [[-7, 7], [-1, 1], [1, 100]]);
      assert.equal(table.get(-1), 1);
    }
  });

  it('hash_update_does_not_grow_or_double_count', () => {
    // Broken version: put() checks the load factor (or bumps size) before looking for the key.
    for (const table of [new ChainingHashTable(), new LinearProbingHashTable()]) {
      for (let key = 0; key < 6; key += 1) table.put(key, key);
      assert.equal(table.capacity(), 8);
      for (let round = 0; round < 5; round += 1) {
        for (let key = 0; key < 6; key += 1) assert.equal(table.put(key, key * round), false);
      }
      assert.equal(table.size(), 6);
      assert.equal(table.capacity(), 8);
      table.put(6, 6); // the 7th key: 4 * 7 > 3 * 8, now it grows
      assert.equal(table.capacity(), 16);
    }
  });
});
