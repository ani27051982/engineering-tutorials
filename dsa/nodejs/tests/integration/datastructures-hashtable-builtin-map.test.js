// DS integration: both hash tables agree with JavaScript's built-in Map on seeded
// random operations (put / get / contains / remove), including the capacity rule.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { ChainingHashTable } from '../../datastructures/hashtable/chaining-hash-table.js';
import { LinearProbingHashTable } from '../../datastructures/hashtable/linear-probing-hash-table.js';
import { mulberry32, randomInt } from '../helpers/random.js';

/** Expected capacity: start at 8, double while 4 * maxSizeSeen > 3 * capacity; it never shrinks. */
function expectedCapacity(maxSizeSeen) {
  let capacity = 8;
  while (4 * maxSizeSeen > 3 * capacity) capacity *= 2;
  return capacity;
}

describe('DS hash tables + built-in Map', () => {
  for (const Table of [ChainingHashTable, LinearProbingHashTable]) {
    it(`${Table.name} behaves like Map`, () => {
      const random = mulberry32(Table === ChainingHashTable ? 1 : 2);
      const table = new Table();
      const map = new Map();
      let maxSize = 0;
      for (let step = 0; step < 5000; step += 1) {
        const key = randomInt(random, -300, 300); // collisions and negative keys guaranteed
        const roll = random();
        if (roll < 0.45) {
          assert.equal(table.put(key, step), !map.has(key));
          map.set(key, step);
        } else if (roll < 0.75) {
          assert.equal(table.remove(key), map.delete(key));
        } else if (map.has(key)) {
          assert.equal(table.get(key), map.get(key));
        } else {
          assert.throws(() => table.get(key), RangeError);
        }
        assert.equal(table.contains(key), map.has(key));
        maxSize = Math.max(maxSize, map.size);
        assert.equal(table.size(), map.size);
      }
      const sortedEntries = [...map.entries()].sort((a, b) => a[0] - b[0]);
      assert.deepEqual(table.items(), sortedEntries);
      assert.deepEqual(table.keys(), sortedEntries.map(([k]) => k));
      assert.equal(table.capacity(), expectedCapacity(maxSize));
    });
  }
});
