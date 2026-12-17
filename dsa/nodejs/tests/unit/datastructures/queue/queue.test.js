// Unit tests for datastructures/queue: circular-buffer Queue in isolation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { Queue, INITIAL_QUEUE_CAPACITY } from '../../../../datastructures/queue/queue.js';
import { EmptyCollectionError } from '../../../../datastructures/errors.js';

describe('Queue', () => {
  it('is empty when created', () => {
    const q = new Queue();
    assert.equal(q.isEmpty(), true);
    assert.equal(q.size(), 0);
    assert.equal(q.capacity(), INITIAL_QUEUE_CAPACITY);
  });

  it('returns values in FIFO order', () => {
    const q = new Queue();
    [1, 2, 3].forEach((x) => q.enqueue(x));
    assert.equal(q.peek(), 1);
    assert.equal(q.dequeue(), 1);
    assert.equal(q.dequeue(), 2);
    assert.equal(q.size(), 1);
  });

  it('throws on dequeue/peek of an empty queue', () => {
    const q = new Queue();
    assert.throws(() => q.dequeue(), EmptyCollectionError);
    assert.throws(() => q.peek(), EmptyCollectionError);
  });

  it('reuses freed slots without growing (wrap-around)', () => {
    const q = new Queue();
    for (let round = 0; round < 10; round += 1) {
      q.enqueue(round);
      q.enqueue(round + 100);
      assert.equal(q.dequeue(), round);
      assert.equal(q.dequeue(), round + 100);
    }
    assert.equal(q.capacity(), INITIAL_QUEUE_CAPACITY);
  });

  it('grows by doubling and unrolls a wrapped buffer in order', () => {
    const q = new Queue();
    [1, 2, 3].forEach((x) => q.enqueue(x));
    q.dequeue();
    q.dequeue();
    [4, 5, 6, 7, 8].forEach((x) => q.enqueue(x)); // wraps, then grows to 8
    assert.equal(q.capacity(), 8);
    assert.deepEqual(q.toList(), [3, 4, 5, 6, 7, 8]);
  });
});
