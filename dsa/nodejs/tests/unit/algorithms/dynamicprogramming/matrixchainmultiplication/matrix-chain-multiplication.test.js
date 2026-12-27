// Unit tests for algorithms/dynamicprogramming/matrixchainmultiplication.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { matrixChain } from '../../../../../algorithms/dynamicprogramming/matrixchainmultiplication/matrix-chain-multiplication.js';

describe('matrixChain', () => {
  it('handles one and two matrices', () => {
    assert.deepEqual(matrixChain([10, 20]), { cost: 0, parenthesization: 'A1' });
    assert.deepEqual(matrixChain([10, 20, 30]), { cost: 6000, parenthesization: '(A1A2)' });
  });
  it('picks the cheaper order for three matrices', () => {
    assert.deepEqual(matrixChain([10, 30, 5, 60]), { cost: 4500, parenthesization: '((A1A2)A3)' });
    assert.deepEqual(matrixChain([40, 20, 30, 10, 30]), { cost: 26000, parenthesization: '((A1(A2A3))A4)' });
  });
  it('solves the CLRS six-matrix example', () => {
    assert.deepEqual(matrixChain([30, 35, 15, 5, 10, 20, 25]), { cost: 15125, parenthesization: '((A1(A2A3))((A4A5)A6))' });
  });
  it('keeps the smallest split on ties', () => {
    assert.equal(matrixChain([10, 10, 10, 10]).parenthesization, '(A1(A2A3))');
  });
  it('throws RangeError on fewer than two dimensions or a non-positive one', () => {
    assert.throws(() => matrixChain([]), RangeError);
    assert.throws(() => matrixChain([5]), RangeError);
    assert.throws(() => matrixChain([10, 0, 5]), RangeError);
    assert.throws(() => matrixChain([10, -2]), RangeError);
  });
  it('keeps the cheap order when another split costs far more than 2^53', () => {
    const d = 2 ** 22; // A2A3 alone would cost 2^66
    assert.deepEqual(matrixChain([1, d, d, d]), { cost: 2 ** 45, parenthesization: '((A1A2)A3)' });
  });
  it('refuses a minimum cost above 2^53 - 1 instead of rounding it', () => {
    assert.throws(() => matrixChain([300_007, 300_007, 300_007]), RangeError);
  });
});
