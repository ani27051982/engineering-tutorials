// Unit tests for algorithms/graphtraversal/connectedcomponents.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { connectedComponents } from '../../../../../algorithms/graphtraversal/connectedcomponents/connected-components.js';

describe('connectedComponents', () => {
  it('returns [] for the empty graph and singletons for isolated vertices', () => {
    assert.deepEqual(connectedComponents(0, []), []);
    assert.deepEqual(connectedComponents(3, []), [[0], [1], [2]]);
  });
  it('treats edges as undirected and normalises the output', () => {
    assert.deepEqual(connectedComponents(6, [[4, 5], [0, 1], [2, 1]]), [[0, 1, 2], [3], [4, 5]]);
    assert.deepEqual(connectedComponents(4, [[3, 0], [2, 1]]), [[0, 3], [1, 2]]);
  });
  it('keeps self-loops and parallel edges harmless', () => {
    assert.deepEqual(connectedComponents(3, [[1, 1], [0, 2], [2, 0]]), [[0, 2], [1]]);
  });
  it('sorts members numerically (10 after 9)', () => {
    const edges = Array.from({ length: 10 }, (_, i) => [10 - i, 9 - i]);
    assert.deepEqual(connectedComponents(11, edges), [[0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10]]);
  });
  it('rejects bad input', () => {
    assert.throws(() => connectedComponents(2, [[0, 5]]), RangeError);
    assert.throws(() => connectedComponents(1.5, []), RangeError);
  });
});
