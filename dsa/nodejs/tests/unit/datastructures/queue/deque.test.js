// Unit tests for datastructures/queue: Deque (double-ended circular buffer) in isolation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { Deque, INITIAL_DEQUE_CAPACITY } from '../../../../datastructures/queue/deque.js';
import { EmptyCollectionError } from '../../../../datastructures/errors.js';

describe('Deque', () => {
  it('starts empty with capacity 4', () => {
    const d = new Deque();
    assert.equal(d.isEmpty(), true);
    assert.equal(d.size(), 0);
    assert.equal(d.capacity(), INITIAL_DEQUE_CAPACITY);
    assert.equal(INITIAL_DEQUE_CAPACITY, 4);
    for (const op of ['popFront', 'popBack', 'peekFront', 'peekBack']) {
      assert.throws(() => d[op](), EmptyCollectionError, op);
    }
  });

  it('works as a stack and as a queue at either end', () => {
    const d = new Deque();
    [1, 2, 3].forEach((x) => d.pushBack(x));
    assert.equal(d.popBack(), 3); // stack at the back
    assert.equal(d.popFront(), 1); // queue
    d.pushFront(0);
    assert.deepEqual(d.toList(), [0, 2]);
    assert.equal(d.peekFront(), 0);
    assert.equal(d.peekBack(), 2);
  });

  it('get indexes from the front and checks bounds', () => {
    const d = new Deque();
    [3, 4].forEach((x) => d.pushBack(x));
    [2, 1].forEach((x) => d.pushFront(x));
    assert.deepEqual([0, 1, 2, 3].map((i) => d.get(i)), [1, 2, 3, 4]);
    assert.throws(() => d.get(4), RangeError);
    assert.throws(() => d.get(-1), RangeError);
  });

  it('doubles when full from either end and never shrinks', () => {
    const d = new Deque();
    for (let i = 0; i < 5; i += 1) d.pushFront(i);
    assert.equal(d.capacity(), 8);
    assert.deepEqual(d.toList(), [4, 3, 2, 1, 0]);
    for (let i = 0; i < 5; i += 1) d.popBack();
    assert.equal(d.capacity(), 8);
    assert.equal(d.isEmpty(), true);
  });

  it('reuses slots while wrapping round without growing', () => {
    const d = new Deque();
    for (let round = 0; round < 20; round += 1) {
      d.pushFront(round);
      d.pushBack(-round);
      assert.equal(d.popBack(), -round);
      assert.equal(d.popFront(), round);
    }
    assert.equal(d.capacity(), 4);
  });
});
