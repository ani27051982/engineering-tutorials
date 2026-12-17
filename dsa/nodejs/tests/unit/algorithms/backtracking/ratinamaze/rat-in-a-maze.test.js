// Unit tests for algorithms/backtracking/ratinamaze.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { ratInMaze } from '../../../../../algorithms/backtracking/ratinamaze/rat-in-a-maze.js';

describe('ratInMaze', () => {
  it('returns [""] for a 1x1 open grid and [] for a 1x1 blocked grid', () => {
    assert.deepEqual(ratInMaze([[1]]), ['']);
    assert.deepEqual(ratInMaze([[0]]), []);
  });
  it('returns [] when the start or the end is blocked', () => {
    assert.deepEqual(ratInMaze([[0, 1], [1, 1]]), []);
    assert.deepEqual(ratInMaze([[1, 1], [1, 0]]), []);
  });
  it('solves the classic 4x4 maze', () => {
    assert.deepEqual(ratInMaze([[1, 0, 0, 0], [1, 1, 0, 1], [1, 1, 0, 0], [0, 1, 1, 1]]), ['DDRDRR', 'DRDDRR']);
  });
  it('lists every simple path of an open 2x2 grid, sorted', () => {
    assert.deepEqual(ratInMaze([[1, 1], [1, 1]]), ['DR', 'RD']);
  });
  it('handles rectangular grids and walled-off ends', () => {
    assert.deepEqual(ratInMaze([[1, 1, 1]]), ['RR']);
    assert.deepEqual(ratInMaze([[1, 0, 1]]), []);
  });
  it('throws RangeError on empty, ragged or non-0/1 grids', () => {
    assert.throws(() => ratInMaze([]), RangeError);
    assert.throws(() => ratInMaze([[]]), RangeError);
    assert.throws(() => ratInMaze([[1, 1], [1]]), RangeError);
    assert.throws(() => ratInMaze([[1, 2], [1, 1]]), RangeError);
  });
});
