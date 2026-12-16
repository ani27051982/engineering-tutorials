// Integration 4: stack + queue working together, and linked list -> dynamic array -> merge sort.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { Stack } from '../../datastructures/stack/stack.js';
import { Queue } from '../../datastructures/queue/queue.js';
import { LinkedList } from '../../datastructures/linkedlist/linked-list.js';
import { DynamicArray } from '../../datastructures/array/dynamic-array.js';
import { mergeSort } from '../../algorithms/sorting/sorting.js';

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

describe('linear structures together', () => {
  it('reverses a queue (including a wrapped buffer) with a stack', () => {
    const q = new Queue();
    [1, 2, 3].forEach((x) => q.enqueue(x));
    q.dequeue(); // force the head away from slot 0 so the buffer wraps
    [4, 5, 6, 7].forEach((x) => q.enqueue(x));
    reverseQueue(q);
    assert.deepEqual(q.toList(), [7, 6, 5, 4, 3, 2]);
  });

  it('linked list -> dynamic array -> merge sort round trip', () => {
    const values = [9, -2, 5, 5, 0, 13, 1];
    const list = LinkedList.from(values);
    list.reverse();
    const array = DynamicArray.from(list);
    assert.deepEqual(array.toList(), [...values].reverse());
    const sorted = mergeSort(array.toList());
    const back = LinkedList.from(sorted);
    assert.deepEqual(back.toList(), [-2, 0, 1, 5, 5, 9, 13]);
    assert.equal(back.size(), values.length);
    assert.equal(array.capacity(), 8);
  });

  it('checks balanced brackets with the stack', () => {
    const pairs = { ')': '(', ']': '[', '}': '{' };
    const balanced = (text) => {
      const stack = new Stack();
      for (const ch of text) {
        if ('([{'.includes(ch)) stack.push(ch);
        else if (ch in pairs) {
          if (stack.isEmpty() || stack.pop() !== pairs[ch]) return false;
        }
      }
      return stack.isEmpty();
    };
    assert.equal(balanced('{[()()]}'), true);
    assert.equal(balanced('([)]'), false);
    assert.equal(balanced('(('), false);
  });
});
