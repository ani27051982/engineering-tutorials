// Regression: the NEW keys of fixtures/regression/algorithms/dynamicprogramming.json
// (lis, edit_distance, matrix_chain). The original keys stay in algorithms-dynamicprogramming.test.js.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { lisLength, lisSequence } from '../../algorithms/dynamicprogramming/longestincreasingsubsequence/longest-increasing-subsequence.js';
import { editDistance } from '../../algorithms/dynamicprogramming/editdistance/edit-distance.js';
import { matrixChain } from '../../algorithms/dynamicprogramming/matrixchainmultiplication/matrix-chain-multiplication.js';

const fixture = loadFixture('algorithms/dynamicprogramming.json');

describe('fixture algorithms/dynamicprogramming.json (new keys)', () => {
  it('has the new keys', () => {
    for (const key of ['lis', 'edit_distance', 'matrix_chain']) assert.ok(fixture[key].length > 0, key);
  });
  for (const c of fixture.lis) {
    it(`lis: ${c.name}`, () => {
      const before = [...c.array];
      assert.equal(lisLength(c.array), c.length);
      assert.deepEqual(lisSequence(c.array), c.sequence);
      assert.deepEqual(c.array, before, 'input must not be mutated');
    });
  }
  for (const c of fixture.edit_distance) {
    it(`edit_distance(${JSON.stringify(c.a)}, ${JSON.stringify(c.b)})`, () => assert.equal(editDistance(c.a, c.b), c.expected));
  }
  for (const c of fixture.matrix_chain) {
    it(`matrix_chain: ${c.name}`, () => {
      if (c.cost === 'error') {
        assert.equal(c.parenthesization, 'error');
        assert.throws(() => matrixChain(c.dims), RangeError);
      } else {
        assert.deepEqual(matrixChain(c.dims), { cost: c.cost, parenthesization: c.parenthesization });
      }
    });
  }
});
