// Unit tests for datastructures/heap/priority-queue: stable min-priority queue.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { PriorityQueue } from '../../../../datastructures/heap/priority-queue.js';
import { EmptyCollectionError } from '../../../../datastructures/errors.js';

describe('PriorityQueue', () => {
  it('is empty when created', () => {
    const queue = new PriorityQueue();
    assert.equal(queue.isEmpty(), true);
    assert.equal(queue.size(), 0);
    assert.throws(() => queue.pop(), EmptyCollectionError);
    assert.throws(() => queue.peek(), EmptyCollectionError);
    assert.deepEqual(queue.drain(), []);
  });

  it('pops the smallest priority first, as [priority, value]', () => {
    const queue = new PriorityQueue();
    queue.push(3, 'c');
    queue.push(1, 'a');
    queue.push(2, 'b');
    queue.push(-5, 'neg');
    assert.deepEqual(queue.peek(), [-5, 'neg']);
    assert.equal(queue.size(), 4);
    assert.deepEqual(queue.drain(), [[-5, 'neg'], [1, 'a'], [2, 'b'], [3, 'c']]);
  });

  it('keeps FIFO order among equal priorities, also across interleaved pops', () => {
    const queue = new PriorityQueue();
    queue.push(2, 'x1');
    queue.push(1, 'y1');
    queue.push(2, 'x2');
    assert.deepEqual(queue.pop(), [1, 'y1']);
    queue.push(2, 'x3');
    queue.push(1, 'y2');
    assert.deepEqual(queue.drain(), [[1, 'y2'], [2, 'x1'], [2, 'x2'], [2, 'x3']]);
  });

  it('the sequence counter is never reset, so later pushes stay behind earlier ones', () => {
    const queue = new PriorityQueue();
    queue.push(0, 'first');
    queue.drain();
    queue.push(0, 'second');
    queue.push(0, 'third');
    assert.deepEqual(queue.drain().map(([, v]) => v), ['second', 'third']);
  });
});
