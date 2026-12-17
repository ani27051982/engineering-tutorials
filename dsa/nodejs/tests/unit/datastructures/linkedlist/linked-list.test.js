// Unit tests for datastructures/linkedlist: LinkedList in isolation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { LinkedList } from '../../../../datastructures/linkedlist/linked-list.js';
import { EmptyCollectionError } from '../../../../datastructures/errors.js';

describe('LinkedList', () => {
  it('pushes at both ends', () => {
    const list = new LinkedList();
    list.pushBack(2);
    list.pushFront(1);
    list.pushBack(3);
    assert.deepEqual(list.toList(), [1, 2, 3]);
    assert.equal(list.size(), 3);
    assert.equal(list.peekFront(), 1);
  });

  it('pops from both ends', () => {
    const list = LinkedList.from([1, 2, 3]);
    assert.equal(list.popFront(), 1);
    assert.equal(list.popBack(), 3);
    assert.equal(list.popBack(), 2);
    assert.equal(list.size(), 0);
  });

  it('keeps the tail correct after popping to empty', () => {
    const list = LinkedList.from([1, 2]);
    list.popBack();
    list.popBack();
    list.pushBack(3); // would be lost if tail still pointed at a removed node
    assert.deepEqual(list.toList(), [3]);
  });

  it('throws EmptyCollectionError on an empty list', () => {
    const list = new LinkedList();
    assert.throws(() => list.popFront(), EmptyCollectionError);
    assert.throws(() => list.popBack(), EmptyCollectionError);
    assert.throws(() => list.peekFront(), EmptyCollectionError);
  });

  it('find returns the first index or -1', () => {
    const list = LinkedList.from([5, 7, 5]);
    assert.equal(list.find(5), 0);
    assert.equal(list.find(7), 1);
    assert.equal(list.find(42), -1);
  });

  it('remove deletes only the first occurrence', () => {
    const list = LinkedList.from([5, 7, 5]);
    assert.equal(list.remove(5), true);
    assert.deepEqual(list.toList(), [7, 5]);
    assert.equal(list.remove(42), false);
  });

  it('removing the tail updates the tail pointer', () => {
    const list = LinkedList.from([1, 2, 3]);
    assert.equal(list.remove(3), true);
    list.pushBack(4);
    assert.deepEqual(list.toList(), [1, 2, 4]);
  });

  it('reverse flips order and keeps both ends usable', () => {
    const list = LinkedList.from([1, 2, 3]);
    list.reverse();
    assert.deepEqual(list.toList(), [3, 2, 1]);
    list.pushBack(0);
    list.pushFront(4);
    assert.deepEqual(list.toList(), [4, 3, 2, 1, 0]);
  });

  it('reverse of empty and single-element lists is a no-op', () => {
    const empty = new LinkedList();
    empty.reverse();
    assert.deepEqual(empty.toList(), []);
    const one = LinkedList.from([9]);
    one.reverse();
    one.pushBack(10);
    assert.deepEqual(one.toList(), [9, 10]);
  });
});
