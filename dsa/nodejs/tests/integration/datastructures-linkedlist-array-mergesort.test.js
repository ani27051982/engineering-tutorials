// Integration 4b: linked list -> dynamic array -> merge sort -> linked list round trip.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { LinkedList } from '../../datastructures/linkedlist/linked-list.js';
import { DynamicArray } from '../../datastructures/array/dynamic-array.js';
import { mergeSort } from '../../algorithms/sorting/mergesort/merge-sort.js';

describe('linked list + dynamic array + merge sort', () => {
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
});
