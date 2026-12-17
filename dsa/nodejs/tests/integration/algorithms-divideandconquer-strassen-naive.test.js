// Integration: Strassen's product equals the naive triple-loop product on seeded random matrices
// of many shapes (square, rectangular, vectors, non-powers of two).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { strassen } from '../../algorithms/divideandconquer/strassen/strassen.js';
import { mulberry32, randomInt, randomInts } from '../helpers/random.js';

/** Schoolbook O(n·m·p) product, the reference. */
function naiveMultiply(a, b) {
  return a.map((row) => b[0].map((_, j) => row.reduce((sum, v, k) => sum + v * b[k][j], 0)));
}

describe('Strassen versus naive multiplication', () => {
  it('agrees on random shapes and values', () => {
    const random = mulberry32(77);
    for (let trial = 0; trial < 120; trial += 1) {
      const rows = randomInt(random, 1, 9);
      const inner = randomInt(random, 1, 9);
      const cols = randomInt(random, 1, 9);
      const a = Array.from({ length: rows }, () => randomInts(random, inner, -9, 9));
      const b = Array.from({ length: inner }, () => randomInts(random, cols, -9, 9));
      assert.deepEqual(strassen(a, b), naiveMultiply(a, b), `${rows}x${inner} times ${inner}x${cols}`);
    }
  });

  it('agrees on a 16x16 product (four levels of recursion)', () => {
    const random = mulberry32(16);
    const a = Array.from({ length: 16 }, () => randomInts(random, 16, -100, 100));
    const b = Array.from({ length: 16 }, () => randomInts(random, 16, -100, 100));
    assert.deepEqual(strassen(a, b), naiveMultiply(a, b));
  });
});
