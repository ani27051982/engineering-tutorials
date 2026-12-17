// Unit tests for algorithms/stringmatching/rabinkarp.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  RABIN_KARP_BASE, RABIN_KARP_MOD, rabinKarpHash, rabinKarpSearch,
} from '../../../../../algorithms/stringmatching/rabinkarp/rabin-karp.js';

describe('rabinKarpHash', () => {
  it('uses base 256 modulo 1_000_000_007', () => {
    assert.equal(RABIN_KARP_BASE, 256);
    assert.equal(RABIN_KARP_MOD, 1_000_000_007);
  });
  it('hashes "" to 0 and follows Horner form', () => {
    assert.equal(rabinKarpHash(''), 0);
    assert.equal(rabinKarpHash('a'), 97);
    assert.equal(rabinKarpHash('ab'), 97 * 256 + 98);
  });
  it('stays in [0, p) for long strings', () => {
    const h = rabinKarpHash('~'.repeat(1000));
    assert.ok(Number.isInteger(h) && h >= 0 && h < RABIN_KARP_MOD);
  });
});

describe('rabinKarpSearch', () => {
  it('finds a single match', () => assert.deepEqual(rabinKarpSearch('ABABDABACDABABCABAB', 'ABABCABAB'), [10]));
  it('finds overlapping matches', () => assert.deepEqual(rabinKarpSearch('aaaaa', 'aaa'), [0, 1, 2]));
  it('rolls correctly across high character codes', () => {
    assert.deepEqual(rabinKarpSearch('~~~~a~~~~a', '~~~a'), [1, 6]);
  });
  it('verifies candidates (colliding strings are not matches)', () => {
    assert.equal(rabinKarpHash('cavsow'), rabinKarpHash('wxuuev'));
    assert.deepEqual(rabinKarpSearch('cavsowwxuuev', 'wxuuev'), [6]);
  });
  it('returns [] for a pattern longer than the text', () => assert.deepEqual(rabinKarpSearch('ab', 'abc'), []));
  it('throws RangeError on an empty pattern', () => assert.throws(() => rabinKarpSearch('abc', ''), RangeError));
});
