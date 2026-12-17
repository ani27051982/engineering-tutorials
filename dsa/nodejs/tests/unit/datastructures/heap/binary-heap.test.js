// Unit tests for datastructures/heap/binary-heap: BinaryHeap, BinaryMinHeap, BinaryMaxHeap.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { BinaryHeap, BinaryMinHeap, BinaryMaxHeap } from '../../../../datastructures/heap/binary-heap.js';
import { EmptyCollectionError } from '../../../../datastructures/errors.js';
import { mulberry32, randomInts } from '../../../helpers/random.js';

describe('BinaryMinHeap', () => {
  it('is empty when created; pop/peek throw; drain gives []', () => {
    const heap = new BinaryMinHeap();
    assert.equal(heap.isEmpty(), true);
    assert.equal(heap.size(), 0);
    assert.throws(() => heap.pop(), EmptyCollectionError);
    assert.throws(() => heap.peek(), EmptyCollectionError);
    assert.deepEqual(heap.drain(), []);
  });

  it('pops in ascending order, duplicates and negatives included', () => {
    const heap = new BinaryMinHeap();
    [5, 3, 8, 3, -1, 0].forEach((x) => heap.push(x));
    assert.equal(heap.peek(), -1);
    assert.equal(heap.size(), 6);
    assert.deepEqual(heap.drain(), [-1, 0, 3, 3, 5, 8]);
    assert.equal(heap.isEmpty(), true);
  });

  it('heapify replaces the contents and does not touch the input array', () => {
    const heap = new BinaryMinHeap();
    heap.push(100);
    const input = [9, 4, 7, 1, 8];
    heap.heapify(input);
    assert.deepEqual(input, [9, 4, 7, 1, 8]);
    assert.equal(heap.size(), 5);
    assert.deepEqual(heap.drain(), [1, 4, 7, 8, 9]);
    heap.heapify([]);
    assert.equal(heap.isEmpty(), true);
  });

  it('agrees with sorting on seeded random inputs', () => {
    const random = mulberry32(2024);
    for (let round = 0; round < 30; round += 1) {
      const xs = randomInts(random, round, -20, 20);
      const heap = new BinaryMinHeap();
      if (round % 2 === 0) heap.heapify(xs);
      else xs.forEach((x) => heap.push(x));
      assert.deepEqual(heap.drain(), [...xs].sort((a, b) => a - b));
    }
  });
});

describe('BinaryMaxHeap', () => {
  it('pops in descending order', () => {
    const heap = new BinaryMaxHeap();
    [5, 3, 8, 3, -1, 0].forEach((x) => heap.push(x));
    assert.equal(heap.peek(), 8);
    assert.deepEqual(heap.drain(), [8, 5, 3, 3, 0, -1]);
    assert.throws(() => heap.pop(), EmptyCollectionError);
  });
});

describe('BinaryHeap with a custom comparator', () => {
  it('orders by the comparator (longest string first)', () => {
    const heap = new BinaryHeap((a, b) => b.length - a.length);
    ['bb', 'a', 'dddd', 'ccc'].forEach((s) => heap.push(s));
    assert.deepEqual(heap.drain(), ['dddd', 'ccc', 'bb', 'a']);
  });

  it('requires a comparator function', () => {
    assert.throws(() => new BinaryHeap(), TypeError);
  });
});
