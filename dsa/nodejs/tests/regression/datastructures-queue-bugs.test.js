// Named regression tests for the deque (contract section 3).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { Deque } from '../../datastructures/queue/deque.js';

describe('DS deque: known bugs', () => {
  it('deque_push_front_wraps_below_zero', () => {
    // Broken version: head = (head - 1) % capacity gives -1 in JavaScript, writing to buffer[-1].
    const d = new Deque();
    d.pushFront(1);
    d.pushFront(2);
    assert.deepEqual(d.toList(), [2, 1]);
    assert.equal(d.get(0), 2);
    assert.equal(d.peekBack(), 1);
    assert.equal(d.capacity(), 4);
  });

  it('deque_grow_while_wrapped_keeps_order', () => {
    // Broken version: growing copies the raw buffer slot by slot instead of unrolling it.
    const d = new Deque();
    d.pushBack(3);
    d.pushBack(4);
    d.pushFront(2);
    d.pushFront(1); // buffer is full and wrapped: [3, 4, 1, 2], head = 2
    d.pushBack(5); // grows to 8
    assert.equal(d.capacity(), 8);
    assert.deepEqual(d.toList(), [1, 2, 3, 4, 5]);
    d.pushFront(0);
    assert.deepEqual(d.toList(), [0, 1, 2, 3, 4, 5]);
  });

  it('deque_pop_back_index_uses_head_plus_size_minus_one', () => {
    // Broken version: popBack reads buffer[size - 1] (forgetting head) or buffer[head + size].
    const d = new Deque();
    [10, 20, 30].forEach((x) => d.pushBack(x));
    d.popFront();
    d.popFront();
    d.pushBack(40);
    d.pushBack(50); // wrapped: logical [30, 40, 50]
    assert.equal(d.popBack(), 50);
    assert.equal(d.popBack(), 40);
    assert.equal(d.popBack(), 30);
    assert.equal(d.isEmpty(), true);
  });
});
