// Unit tests for datastructures/linkedlist: DoublyLinkedList in isolation.
// Every structural check looks at BOTH directions (toList and toListReverse).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { DoublyLinkedList } from '../../../../datastructures/linkedlist/doubly-linked-list.js';
import { EmptyCollectionError } from '../../../../datastructures/errors.js';

/** Asserts the list reads `expected` forwards and its reverse backwards. */
function assertBothWays(list, expected) {
  assert.deepEqual(list.toList(), expected);
  assert.deepEqual(list.toListReverse(), [...expected].reverse());
  assert.equal(list.size(), expected.length);
}

describe('DoublyLinkedList', () => {
  it('starts empty and rejects peeks/pops', () => {
    const list = new DoublyLinkedList();
    assertBothWays(list, []);
    for (const op of ['popFront', 'popBack', 'peekFront', 'peekBack']) {
      assert.throws(() => list[op](), EmptyCollectionError, op);
    }
  });

  it('pushes and pops at both ends in O(1)', () => {
    const list = new DoublyLinkedList();
    list.pushBack(2);
    list.pushFront(1);
    list.pushBack(3);
    assertBothWays(list, [1, 2, 3]);
    assert.equal(list.peekFront(), 1);
    assert.equal(list.peekBack(), 3);
    assert.equal(list.popBack(), 3);
    assert.equal(list.popFront(), 1);
    assertBothWays(list, [2]);
  });

  it('get walks from the nearer end and checks bounds', () => {
    const list = DoublyLinkedList.from([10, 20, 30, 40, 50]);
    assert.deepEqual([0, 1, 2, 3, 4].map((i) => list.get(i)), [10, 20, 30, 40, 50]);
    for (const bad of [-1, 5, 1.5]) assert.throws(() => list.get(bad), RangeError);
  });

  it('insert at the front, middle and end (index == size appends)', () => {
    const list = new DoublyLinkedList();
    list.insert(0, 'b');
    list.insert(0, 'a');
    list.insert(2, 'd');
    list.insert(2, 'c');
    assertBothWays(list, ['a', 'b', 'c', 'd']);
    assert.throws(() => list.insert(-1, 'x'), RangeError);
    assert.throws(() => list.insert(5, 'x'), RangeError);
    assertBothWays(list, ['a', 'b', 'c', 'd']); // failed inserts changed nothing
  });

  it('removeAt returns the value and relinks both neighbours', () => {
    const list = DoublyLinkedList.from([1, 2, 3, 4]);
    assert.equal(list.removeAt(1), 2);
    assert.equal(list.removeAt(2), 4); // the tail
    assert.equal(list.removeAt(0), 1); // the head
    assertBothWays(list, [3]);
    assert.throws(() => list.removeAt(1), RangeError);
    assert.throws(() => new DoublyLinkedList().removeAt(0), RangeError);
  });

  it('find and remove act on the first occurrence', () => {
    const list = DoublyLinkedList.from([5, 7, 5, 9]);
    assert.equal(list.find(5), 0);
    assert.equal(list.find(9), 3);
    assert.equal(list.find(4), -1);
    assert.equal(list.remove(5), true);
    assertBothWays(list, [7, 5, 9]);
    assert.equal(list.remove(4), false);
  });

  it('reverse works on empty, single and longer lists', () => {
    const empty = new DoublyLinkedList();
    empty.reverse();
    assertBothWays(empty, []);
    const single = DoublyLinkedList.from([1]);
    single.reverse();
    assertBothWays(single, [1]);
    const list = DoublyLinkedList.from([1, 2, 3, 4]);
    list.reverse();
    assertBothWays(list, [4, 3, 2, 1]);
    list.pushFront(5);
    assertBothWays(list, [5, 4, 3, 2, 1]);
  });

  it('is iterable', () => {
    assert.deepEqual([...DoublyLinkedList.from('abc')], ['a', 'b', 'c']);
  });
});
