// Regression: replays every operation script in the shared data-structure fixtures.
// Expected values come from tools/generate_fixtures.py; any difference is a bug here.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture, runScript } from '../helpers/fixtures.js';
import { DynamicArray } from '../../datastructures/array/dynamic-array.js';
import { LinkedList } from '../../datastructures/linkedlist/linked-list.js';
import { Stack } from '../../datastructures/stack/stack.js';
import { Queue } from '../../datastructures/queue/queue.js';
import { BinarySearchTree } from '../../datastructures/binarysearchtree/binary-search-tree.js';

const structures = {
  array: () => new DynamicArray(),
  linkedlist: () => new LinkedList(),
  stack: () => new Stack(),
  queue: () => new Queue(),
  binarysearchtree: () => new BinarySearchTree(),
};

for (const [fixture, create] of Object.entries(structures)) {
  describe(`fixture ${fixture}.json`, () => {
    const { cases } = loadFixture(fixture);
    it('has cases', () => assert.ok(cases.length > 0));
    for (const { name, ops, expected } of cases) {
      it(name, () => {
        assert.deepEqual(runScript(create(), ops), expected);
      });
    }
  });
}
