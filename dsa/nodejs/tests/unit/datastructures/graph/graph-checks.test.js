// Unit tests for datastructures/graph/graph-checks: shared argument validation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { checkGraphVertex, checkNewEdge, checkVertexCount } from '../../../../datastructures/graph/graph-checks.js';

describe('graph checks', () => {
  it('vertex count must be a non-negative integer', () => {
    checkVertexCount(0);
    checkVertexCount(5);
    for (const bad of [-1, 2.5, NaN]) assert.throws(() => checkVertexCount(bad), RangeError);
  });

  it('vertices must lie in [0, n)', () => {
    checkGraphVertex(0, 1);
    for (const bad of [-1, 3, 1.5]) assert.throws(() => checkGraphVertex(bad, 3), RangeError);
  });

  it('a new edge needs two distinct valid endpoints', () => {
    checkNewEdge(0, 2, 3);
    assert.throws(() => checkNewEdge(1, 1, 3), RangeError);
    assert.throws(() => checkNewEdge(0, 3, 3), RangeError);
  });
});
