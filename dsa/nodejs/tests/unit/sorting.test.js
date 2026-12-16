// Unit tests for algorithms/sorting: every sort in isolation.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  insertionSort, mergeSort, quickSort, heapSort, countingSort,
} from '../../algorithms/sorting/sorting.js';

const comparisonSorts = { insertionSort, mergeSort, quickSort, heapSort };
const allSorts = { ...comparisonSorts, countingSort };

const samples = [
  [],
  [7],
  [2, 1],
  [1, 2, 3, 4, 5],
  [5, 4, 3, 2, 1],
  [3, 1, 3, 2, 1, 3],
  [0, -5, 12, -1, 7, -5],
  [4, 4, 4, 4],
];

for (const [name, sort] of Object.entries(allSorts)) {
  describe(name, () => {
    it('sorts numbers ascending (numerically, not as strings)', () => {
      for (const input of samples) {
        assert.deepEqual(sort(input), [...input].sort((a, b) => a - b), `input ${JSON.stringify(input)}`);
      }
      assert.deepEqual(sort([10, 9, 100, 1]), [1, 9, 10, 100]);
    });

    it('never mutates its input and returns a new array', () => {
      const input = Object.freeze([3, 1, 2]);
      const out = sort(input);
      assert.deepEqual(input, [3, 1, 2]);
      assert.notEqual(out, input);
    });
  });
}

for (const [name, sort] of Object.entries(comparisonSorts)) {
  it(`${name} accepts a custom comparator (descending strings)`, () => {
    assert.deepEqual(sort(['b', 'c', 'a'], (x, y) => (x < y ? 1 : x > y ? -1 : 0)), ['c', 'b', 'a']);
  });
}

describe('stability', () => {
  const people = [
    { name: 'Ann', age: 30 }, { name: 'Bob', age: 25 }, { name: 'Cid', age: 30 }, { name: 'Dee', age: 25 },
  ];
  const byAge = (a, b) => a.age - b.age;
  for (const [name, sort] of Object.entries({ insertionSort, mergeSort })) {
    it(`${name} keeps equal keys in input order`, () => {
      assert.deepEqual(sort(people, byAge).map((p) => p.name), ['Bob', 'Dee', 'Ann', 'Cid']);
    });
  }
});

it('countingSort rejects non-integers', () => {
  assert.throws(() => countingSort([1, 2.5]), TypeError);
});
