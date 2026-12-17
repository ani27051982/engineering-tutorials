// Unit tests for algorithms/shortestpath/astar.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { astarGrid } from '../../../../../algorithms/shortestpath/astar/astar.js';

describe('astarGrid', () => {
  it('walks an open grid in Manhattan distance', () => {
    assert.equal(astarGrid(['...', '...', '...'], [0, 0], [2, 2]), 4);
  });
  it('detours around walls', () => {
    assert.equal(astarGrid(['....', '.##.', '....'], [0, 0], [2, 3]), 5);
    assert.equal(astarGrid(['.#.', '.#.', '...'], [0, 0], [0, 2]), 6);
  });
  it('returns -1 when walls cut the grid', () => {
    assert.equal(astarGrid(['.#.', '.#.', '.#.'], [0, 0], [0, 2]), -1);
  });
  it('returns 0 for start == goal and -1 for a start or goal on a wall', () => {
    assert.equal(astarGrid(['.'], [0, 0], [0, 0]), 0);
    assert.equal(astarGrid(['#.'], [0, 0], [0, 1]), -1);
    assert.equal(astarGrid(['.#'], [0, 0], [0, 1]), -1);
    assert.equal(astarGrid(['#'], [0, 0], [0, 0]), -1);
  });
  it('finds the optimal length when the heuristic points into a dead end', () => {
    // The goal is straight above the start, behind a wall: the way out is through the bottom.
    const grid = [
      '.......',
      '.#####.',
      '.#...#.',
      '.#...#.',
      '.......',
    ];
    assert.equal(astarGrid(grid, [2, 3], [0, 3]), 12);
  });
  it('rejects out-of-grid positions and malformed grids', () => {
    assert.throws(() => astarGrid(['..'], [0, 0], [1, 0]), RangeError);
    assert.throws(() => astarGrid(['..'], [-1, 0], [0, 1]), RangeError);
    assert.throws(() => astarGrid([], [0, 0], [0, 0]), RangeError);
    assert.throws(() => astarGrid(['..', '.'], [0, 0], [0, 1]), RangeError);
    assert.throws(() => astarGrid(['.x'], [0, 0], [0, 1]), RangeError);
  });
});
