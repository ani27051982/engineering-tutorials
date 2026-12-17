// Unit tests for datastructures/hashtable: ChainingHashTable in isolation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { ChainingHashTable } from '../../../../datastructures/hashtable/chaining-hash-table.js';

describe('ChainingHashTable', () => {
  it('starts empty with capacity 8', () => {
    const table = new ChainingHashTable();
    assert.equal(table.isEmpty(), true);
    assert.equal(table.size(), 0);
    assert.equal(table.capacity(), 8);
    assert.deepEqual(table.keys(), []);
    assert.deepEqual(table.items(), []);
  });

  it('put returns true for a new key and false for an update', () => {
    const table = new ChainingHashTable();
    assert.equal(table.put(5, 'five'), true);
    assert.equal(table.put(5, 'FIVE'), false);
    assert.equal(table.get(5), 'FIVE');
    assert.equal(table.size(), 1);
  });

  it('get of a missing key throws RangeError; contains/remove just answer', () => {
    const table = new ChainingHashTable();
    table.put(1, 1);
    assert.throws(() => table.get(2), RangeError);
    assert.equal(table.contains(2), false);
    assert.equal(table.remove(2), false);
    assert.equal(table.contains(1.5), false);
    assert.equal(table.remove('1'), false);
  });

  it('rejects non-integer keys on put', () => {
    const table = new ChainingHashTable();
    assert.throws(() => table.put(1.5, 'x'), RangeError);
    assert.throws(() => table.put('1', 'x'), RangeError);
    assert.equal(table.size(), 0);
  });

  it('handles colliding and negative keys', () => {
    const table = new ChainingHashTable();
    for (const key of [1, 9, 17, -7, -1]) table.put(key, key * 10);
    assert.deepEqual(table.keys(), [-7, -1, 1, 9, 17]);
    assert.equal(table.remove(9), true);
    assert.equal(table.get(17), 170);
    assert.equal(table.get(-7), -70);
    assert.deepEqual(table.items(), [[-7, -70], [-1, -10], [1, 10], [17, 170]]);
  });

  it('doubles when the 7th, 13th, 25th key arrives and never shrinks', () => {
    const table = new ChainingHashTable();
    const capacities = [];
    for (let key = 0; key < 25; key += 1) {
      table.put(key * 3, key);
      capacities.push(table.capacity());
    }
    assert.equal(capacities[5], 8);
    assert.equal(capacities[6], 16);
    assert.equal(capacities[11], 16);
    assert.equal(capacities[12], 32);
    assert.equal(capacities[24], 64);
    for (let key = 0; key < 25; key += 1) assert.equal(table.get(key * 3), key);
    for (let key = 0; key < 25; key += 1) table.remove(key * 3);
    assert.equal(table.isEmpty(), true);
    assert.equal(table.capacity(), 64);
  });

  it('items returns copies', () => {
    const table = new ChainingHashTable();
    table.put(1, 'a');
    table.items()[0][1] = 'changed';
    assert.equal(table.get(1), 'a');
  });
});
