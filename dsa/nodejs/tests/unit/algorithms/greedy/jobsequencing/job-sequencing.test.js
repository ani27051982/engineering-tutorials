// Unit tests for algorithms/greedy/jobsequencing.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { jobSequencing } from '../../../../../algorithms/greedy/jobsequencing/job-sequencing.js';

describe('jobSequencing', () => {
  it('returns an empty schedule for no jobs', () => {
    assert.deepEqual(jobSequencing([]), { profit: 0, count: 0, schedule: [] });
  });
  it('solves the classic example', () => {
    const jobs = [['a', 2, 100], ['b', 1, 19], ['c', 2, 27], ['d', 1, 25], ['e', 3, 15]];
    assert.deepEqual(jobSequencing(jobs), { profit: 142, count: 3, schedule: ['c', 'a', 'e'] });
  });
  it('skips jobs with no free slot and omits empty slots', () => {
    assert.deepEqual(jobSequencing([['a', 5, 10], ['b', 5, 20]]), { profit: 30, count: 2, schedule: ['a', 'b'] });
  });
  it('breaks profit ties by input order and schedules zero-profit jobs', () => {
    assert.deepEqual(jobSequencing([['x', 1, 0], ['y', 1, 0]]), { profit: 0, count: 1, schedule: ['x'] });
  });
  it('throws RangeError on a deadline < 1 or a negative profit', () => {
    assert.throws(() => jobSequencing([['a', 0, 5]]), RangeError);
    assert.throws(() => jobSequencing([['a', 1, -5]]), RangeError);
  });
});
