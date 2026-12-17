// Unit tests for algorithms/greedy/huffmancoding.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { huffmanCodes, huffmanTotalBits } from '../../../../../algorithms/greedy/huffmancoding/huffman-coding.js';

/** No code is a prefix of another. */
function isPrefixFree(codes) {
  const list = codes.map(([, code]) => code);
  return list.every((a, i) => list.every((b, j) => i === j || !b.startsWith(a)));
}

const CLRS = [['a', 45], ['b', 13], ['c', 12], ['d', 16], ['e', 9], ['f', 5]];

describe('huffmanCodes', () => {
  it('builds the CLRS codes in input order', () => {
    assert.deepEqual(huffmanCodes(CLRS), [['a', '0'], ['b', '101'], ['c', '100'], ['d', '111'], ['e', '1101'], ['f', '1100']]);
    assert.equal(huffmanTotalBits(CLRS), 224);
  });
  it('gives a lone symbol the code "0"', () => {
    assert.deepEqual(huffmanCodes([['x', 3]]), [['x', '0']]);
    assert.equal(huffmanTotalBits([['x', 3]]), 3);
  });
  it('gives two symbols one bit each, first popped on the left', () => {
    assert.deepEqual(huffmanCodes([['a', 5], ['b', 2]]), [['a', '1'], ['b', '0']]);
  });
  it('produces prefix-free codes on skewed (Fibonacci) frequencies', () => {
    const freqs = [1, 1, 2, 3, 5, 8, 13, 21, 34, 55].map((f, i) => [`s${i}`, f]);
    const codes = huffmanCodes(freqs);
    assert.ok(isPrefixFree(codes));
    assert.equal(codes.at(-1)[1], '0'); // 55 < 88 (the rest), so it is popped first: one bit, on the left
    assert.equal(Math.max(...codes.map(([, c]) => c.length)), 9);
  });
  it('throws RangeError on empty, non-positive or duplicate input', () => {
    assert.throws(() => huffmanCodes([]), RangeError);
    assert.throws(() => huffmanCodes([['a', 0], ['b', 1]]), RangeError);
    assert.throws(() => huffmanCodes([['a', 1], ['a', 2]]), RangeError);
    assert.throws(() => huffmanTotalBits([]), RangeError);
  });
});
