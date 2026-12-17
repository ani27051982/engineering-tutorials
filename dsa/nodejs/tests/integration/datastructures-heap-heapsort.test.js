// DS integration: draining the tutorial heaps sorts exactly like the heap sort lesson.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { BinaryMinHeap, BinaryMaxHeap } from '../../datastructures/heap/binary-heap.js';
import { PriorityQueue } from '../../datastructures/heap/priority-queue.js';
import { heapSort } from '../../algorithms/sorting/heapsort/heap-sort.js';
import { mergeSort } from '../../algorithms/sorting/mergesort/merge-sort.js';
import { mulberry32, randomInts } from '../helpers/random.js';

describe('DS heap + heap sort', () => {
  const random = mulberry32(11);
  const inputs = [[], [1], [2, 2, 2], [5, -1, 3], ...Array.from({ length: 30 }, (_, i) => randomInts(random, i * 3, -40, 40))];

  it('min-heap drain (built by heapify or by pushes) equals heapSort', () => {
    for (const xs of inputs) {
      const heapified = new BinaryMinHeap();
      heapified.heapify(xs);
      const pushed = new BinaryMinHeap();
      xs.forEach((x) => pushed.push(x));
      const expected = heapSort(xs);
      assert.deepEqual(heapified.drain(), expected);
      assert.deepEqual(pushed.drain(), expected);
    }
  });

  it('max-heap drain equals heapSort reversed', () => {
    for (const xs of inputs) {
      const heap = new BinaryMaxHeap();
      heap.heapify(xs);
      assert.deepEqual(heap.drain(), heapSort(xs).reverse());
    }
  });

  it('the priority queue is a STABLE sort by priority (agrees with stable merge sort)', () => {
    for (const xs of inputs) {
      const queue = new PriorityQueue();
      xs.forEach((priority, index) => queue.push(priority, `item${index}`));
      const tagged = xs.map((priority, index) => [priority, `item${index}`]);
      const expected = mergeSort(tagged, (a, b) => a[0] - b[0]);
      assert.deepEqual(queue.drain(), expected);
    }
  });
});
