// Unit tests for algorithms/graphtraversal/bipartitecheck.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { bipartiteColoring, isBipartite } from '../../../../../algorithms/graphtraversal/bipartitecheck/bipartite-check.js';

describe('bipartiteColoring / isBipartite', () => {
  it('colours an even cycle with the smallest vertex 0', () => {
    assert.deepEqual(bipartiteColoring(4, [[0, 1], [1, 2], [2, 3], [3, 0]]), [0, 1, 0, 1]);
    assert.equal(isBipartite(4, [[0, 1], [1, 2], [2, 3], [3, 0]]), true);
  });
  it('rejects odd cycles and self-loops', () => {
    assert.deepEqual(bipartiteColoring(3, [[0, 1], [1, 2], [2, 0]]), []);
    assert.equal(isBipartite(3, [[0, 1], [1, 2], [2, 0]]), false);
    assert.equal(isBipartite(1, [[0, 0]]), false);
  });
  it('gives each component its own canonical colouring', () => {
    assert.deepEqual(bipartiteColoring(5, [[0, 1], [4, 3], [3, 2]]), [0, 1, 0, 1, 0]);
  });
  it('pins the smallest vertex to 0 even when it is reached last', () => {
    assert.deepEqual(bipartiteColoring(3, [[2, 1], [1, 0]]), [0, 1, 0]);
  });
  it('treats the empty graph as bipartite with an empty colouring', () => {
    assert.equal(isBipartite(0, []), true);
    assert.deepEqual(bipartiteColoring(0, []), []);
  });
  it('accepts parallel edges', () => assert.equal(isBipartite(2, [[0, 1], [1, 0]]), true));
  it('rejects bad input', () => {
    assert.throws(() => isBipartite(2, [[0, 2]]), RangeError);
    assert.throws(() => bipartiteColoring(-3, []), RangeError);
  });
});
