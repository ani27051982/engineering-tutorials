// Unit tests for algorithms/greedy/activityselection.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { activitySelection } from '../../../../../algorithms/greedy/activityselection/activity-selection.js';

describe('activitySelection', () => {
  it('returns [] for no activities', () => assert.deepEqual(activitySelection([]), []));
  it('takes a single activity', () => assert.deepEqual(activitySelection([[2, 5]]), [0]));
  it('solves the classic example with original indices', () => {
    const acts = [[1, 4], [3, 5], [0, 6], [5, 7], [3, 9], [5, 9], [6, 10], [8, 11], [8, 12], [2, 14], [12, 16]];
    assert.deepEqual(activitySelection(acts), [0, 3, 7, 10]);
  });
  it('allows touching, zero-length and negative-time activities', () => {
    assert.deepEqual(activitySelection([[-3, -1], [-1, -1], [-1, 2]]), [0, 1, 2]);
  });
  it('picks in finish order with the start/index tie-break', () => {
    assert.deepEqual(activitySelection([[5, 6], [1, 2], [1, 2]]), [1, 0]);
  });
  it('throws RangeError when an activity starts after it finishes', () => {
    assert.throws(() => activitySelection([[1, 3], [4, 2]]), RangeError);
  });
  it('does not mutate the input', () => {
    const acts = Object.freeze([Object.freeze([3, 4]), Object.freeze([1, 2])]);
    assert.deepEqual(activitySelection(acts), [1, 0]);
  });
});
