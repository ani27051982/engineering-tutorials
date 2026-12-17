// Unit tests for datastructures/linkedlist: CircularLinkedList in isolation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { CircularLinkedList } from '../../../../datastructures/linkedlist/circular-linked-list.js';
import { EmptyCollectionError } from '../../../../datastructures/errors.js';

describe('CircularLinkedList', () => {
  it('starts empty; peeks and popFront throw', () => {
    const list = new CircularLinkedList();
    assert.equal(list.size(), 0);
    assert.deepEqual(list.toList(), []);
    assert.throws(() => list.popFront(), EmptyCollectionError);
    assert.throws(() => list.peekFront(), EmptyCollectionError);
    assert.throws(() => list.peekBack(), EmptyCollectionError);
  });

  it('pushFront and pushBack keep head and tail right', () => {
    const list = new CircularLinkedList();
    list.pushBack(2);
    list.pushFront(1);
    list.pushBack(3);
    assert.deepEqual(list.toList(), [1, 2, 3]);
    assert.equal(list.peekFront(), 1);
    assert.equal(list.peekBack(), 3);
    assert.equal(list.popFront(), 1);
    assert.deepEqual(list.toList(), [2, 3]);
  });

  it('rotate moves the head forward k mod size steps', () => {
    const list = CircularLinkedList.from([1, 2, 3, 4, 5]);
    list.rotate(2);
    assert.deepEqual(list.toList(), [3, 4, 5, 1, 2]);
    list.rotate(0);
    list.rotate(5);
    assert.deepEqual(list.toList(), [3, 4, 5, 1, 2]);
    assert.throws(() => list.rotate(-1), RangeError);
    const empty = new CircularLinkedList();
    empty.rotate(3); // no-op
    assert.throws(() => empty.rotate(-2), RangeError, 'checked even when empty');
  });

  it('cycle wraps round the ring', () => {
    const list = CircularLinkedList.from([1, 2, 3]);
    assert.deepEqual(list.cycle(7), [1, 2, 3, 1, 2, 3, 1]);
    assert.deepEqual(list.cycle(0), []);
    assert.throws(() => list.cycle(-1), RangeError);
    assert.deepEqual(new CircularLinkedList().cycle(4), []);
  });

  it('find and remove count from the head', () => {
    const list = CircularLinkedList.from([4, 5, 4, 6]);
    assert.equal(list.find(4), 0);
    assert.equal(list.find(6), 3);
    assert.equal(list.find(9), -1);
    assert.equal(list.remove(4), true);
    assert.deepEqual(list.toList(), [5, 4, 6]);
    assert.equal(list.remove(6), true); // the tail
    assert.equal(list.peekBack(), 4);
    assert.equal(list.remove(9), false);
    assert.equal(new CircularLinkedList().remove(1), false);
  });

  it('josephus gives the elimination order and empties the list', () => {
    const list = CircularLinkedList.from([1, 2, 3, 4, 5, 6, 7]);
    assert.deepEqual(list.josephus(3), [3, 6, 2, 7, 5, 1, 4]);
    assert.equal(list.size(), 0);
    assert.deepEqual(CircularLinkedList.from([1, 2, 3]).josephus(1), [1, 2, 3]);
    assert.deepEqual(new CircularLinkedList().josephus(2), []);
    assert.throws(() => new CircularLinkedList().josephus(0), RangeError);
    const kept = CircularLinkedList.from([1, 2]);
    assert.throws(() => kept.josephus(0), RangeError);
    assert.deepEqual(kept.toList(), [1, 2], 'a failed josephus changes nothing');
  });
});
