// Named regression tests for the heaps and the priority queue (contract section 5).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { BinaryMinHeap, BinaryMaxHeap } from '../../datastructures/heap/binary-heap.js';
import { PriorityQueue } from '../../datastructures/heap/priority-queue.js';
import { EmptyCollectionError } from '../../datastructures/errors.js';

describe('DS heap: known bugs', () => {
  it('heap_pop_last_element', () => {
    // Broken version: pop() moves the last element to the root even when it WAS the root,
    // so the heap still holds one element afterwards.
    const heap = new BinaryMinHeap();
    heap.push(42);
    assert.equal(heap.pop(), 42);
    assert.equal(heap.size(), 0);
    assert.throws(() => heap.peek(), EmptyCollectionError);
  });

  it('heap_sift_down_picks_smaller_child (larger for max-heap)', () => {
    // Broken version: sift-down always swaps with the LEFT child, putting 9 above 2.
    const min = new BinaryMinHeap();
    min.heapify([1, 9, 2, 10, 11, 3, 4]);
    assert.equal(min.pop(), 1);
    assert.equal(min.pop(), 2); // only correct if 2 (right child) was promoted, not 9
    assert.deepEqual(min.drain(), [3, 4, 9, 10, 11]);

    const max = new BinaryMaxHeap();
    max.heapify([20, 3, 15, 1, 2, 10, 12]);
    assert.equal(max.pop(), 20);
    assert.equal(max.pop(), 15);
    assert.deepEqual(max.drain(), [12, 10, 3, 2, 1]);
  });

  it('priority_queue_equal_priorities_are_fifo', () => {
    // Broken version: ordering by priority alone; a binary heap then scrambles equal keys.
    const queue = new PriorityQueue();
    const names = Array.from({ length: 10 }, (_, i) => `job${i}`);
    for (const name of names) queue.push(5, name);
    queue.push(1, 'urgent');
    assert.deepEqual(queue.pop(), [1, 'urgent']);
    assert.deepEqual(queue.drain().map(([, name]) => name), names);
  });
});
