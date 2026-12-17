// Unit tests for algorithms/graphutil/min-heap.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { MinHeap } from '../../../../algorithms/graphutil/min-heap.js';

describe('MinHeap', () => {
  it('pops in ascending priority order', () => {
    const heap = new MinHeap();
    [5, 1, 4, 1, 3, 9, 2].forEach((p) => heap.push(p, `v${p}`));
    const popped = [];
    while (heap.size() > 0) popped.push(heap.pop()[0]);
    assert.deepEqual(popped, [1, 1, 2, 3, 4, 5, 9]);
    assert.equal(heap.pop(), undefined);
  });
  it('peek returns the minimum without removing it', () => {
    const heap = new MinHeap();
    assert.equal(heap.peek(), undefined);
    heap.push(3, 'c');
    heap.push(1, 'a');
    assert.deepEqual(heap.peek(), [1, 'a']);
    assert.equal(heap.size(), 2);
  });
});
