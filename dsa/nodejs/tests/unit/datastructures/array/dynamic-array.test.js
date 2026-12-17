// Unit tests for datastructures/array: DynamicArray in isolation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { DynamicArray, INITIAL_CAPACITY } from '../../../../datastructures/array/dynamic-array.js';

describe('DynamicArray', () => {
  it('starts empty with capacity 4', () => {
    const a = new DynamicArray();
    assert.equal(a.size(), 0);
    assert.equal(a.capacity(), INITIAL_CAPACITY);
    assert.deepEqual(a.toList(), []);
  });

  it('doubles capacity only when full and never shrinks', () => {
    const a = new DynamicArray();
    const seen = [];
    for (let i = 0; i < 9; i += 1) {
      a.push(i);
      seen.push(a.capacity());
    }
    assert.deepEqual(seen, [4, 4, 4, 4, 8, 8, 8, 8, 16]);
    while (a.size() > 0) a.remove(0);
    assert.equal(a.capacity(), 16);
  });

  it('get and set work in range', () => {
    const a = DynamicArray.from([10, 20, 30]);
    a.set(1, 25);
    assert.equal(a.get(1), 25);
    assert.deepEqual([...a], [10, 25, 30]);
  });

  it('insert at front, middle and end (index === size allowed)', () => {
    const a = DynamicArray.from([1, 3]);
    a.insert(0, 0);
    a.insert(2, 2);
    a.insert(4, 4);
    assert.deepEqual(a.toList(), [0, 1, 2, 3, 4]);
    assert.equal(a.capacity(), 8);
  });

  it('remove returns the removed element and shifts left', () => {
    const a = DynamicArray.from(['a', 'b', 'c']);
    assert.equal(a.remove(1), 'b');
    assert.deepEqual(a.toList(), ['a', 'c']);
  });

  it('indexOf finds the first match or -1', () => {
    const a = DynamicArray.from([5, 7, 5]);
    assert.equal(a.indexOf(5), 0);
    assert.equal(a.indexOf(9), -1);
  });

  it('throws RangeError for every out-of-range index', () => {
    const a = DynamicArray.from([1]);
    assert.throws(() => a.get(1), RangeError);
    assert.throws(() => a.get(-1), RangeError);
    assert.throws(() => a.set(1, 0), RangeError);
    assert.throws(() => a.insert(2, 0), RangeError);
    assert.throws(() => a.remove(1), RangeError);
    assert.throws(() => a.get(0.5), RangeError);
    assert.throws(() => new DynamicArray().remove(0), RangeError);
  });

  it('toList returns a copy that does not alias internal storage', () => {
    const a = DynamicArray.from([1, 2]);
    const copy = a.toList();
    copy.push(99);
    assert.deepEqual(a.toList(), [1, 2]);
  });
});
