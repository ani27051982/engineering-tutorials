// Integration 4a: reverse a queue (including a wrapped circular buffer) with the tutorial stack.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { Stack } from '../../datastructures/stack/stack.js';
import { Queue } from '../../datastructures/queue/queue.js';

/**
 * Reverses a queue in place using the tutorial stack: drain into the stack
 * (LIFO flips the order), then drain back.
 * @param {Queue<number>} queue
 */
function reverseQueue(queue) {
  const stack = new Stack();
  while (!queue.isEmpty()) stack.push(queue.dequeue());
  while (!stack.isEmpty()) queue.enqueue(stack.pop());
}

describe('stack + queue', () => {
  it('reverses a queue (including a wrapped buffer) with a stack', () => {
    const q = new Queue();
    [1, 2, 3].forEach((x) => q.enqueue(x));
    q.dequeue(); // force the head away from slot 0 so the buffer wraps
    [4, 5, 6, 7].forEach((x) => q.enqueue(x));
    reverseQueue(q);
    assert.deepEqual(q.toList(), [7, 6, 5, 4, 3, 2]);
  });
});
