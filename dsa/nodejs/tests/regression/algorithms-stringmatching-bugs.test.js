// Named regression tests for the string-matching lessons. The test name says which bug; the
// comment says what the broken version did.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { naiveSearch } from '../../algorithms/stringmatching/naive/naive-search.js';
import { prefixFunction, kmpSearch } from '../../algorithms/stringmatching/kmp/kmp.js';
import { rabinKarpHash, rabinKarpSearch } from '../../algorithms/stringmatching/rabinkarp/rabin-karp.js';
import { zArray, zSearch } from '../../algorithms/stringmatching/zalgorithm/z-algorithm.js';
import { manacher } from '../../algorithms/stringmatching/manacher/manacher.js';

it('naiveSearch finds a match that ends at the end of the text', () => {
  // Broken version: `i < n - m` skipped the last alignment, so the whole text never matched itself.
  assert.deepEqual(naiveSearch('abc', 'abc'), [0]);
  assert.deepEqual(naiveSearch('xxabc', 'abc'), [2]);
});

it('kmpSearch keeps the border after a match (overlapping matches)', () => {
  // Broken version: k = 0 after a match found only [0, 2] in "aaaa".
  assert.deepEqual(kmpSearch('aaaa', 'aa'), [0, 1, 2]);
  assert.deepEqual(kmpSearch('abababa', 'aba'), [0, 2, 4]);
});

it('prefixFunction uses pi[0] = 0, not the -1 convention', () => {
  assert.deepEqual(prefixFunction('a'), [0]);
  assert.deepEqual(prefixFunction('aabaaab'), [0, 1, 0, 1, 2, 2, 3]);
});

it('rabinKarpSearch verifies hash hits (collision)', () => {
  // "cavsow" and "wxuuev" share the hash 249489309. Broken version: no character check reported
  // every window of the text below whose hash matched: [0, 6, 12] instead of [6].
  assert.equal(rabinKarpHash('cavsow'), rabinKarpHash('wxuuev'));
  assert.deepEqual(rabinKarpSearch('cavsowwxuuevcavsow', 'wxuuev'), [6]);
});

it('rabinKarpSearch normalises the rolling subtraction (no negative hash)', () => {
  // Broken version: JS % kept a negative remainder after removing a high character, so later
  // windows never matched. A high-code character leaving the window triggers it.
  assert.deepEqual(rabinKarpSearch('~~~~~a~', 'a~'), [5]);
  assert.deepEqual(rabinKarpSearch('zzzzzzzzzzab', 'ab'), [10]);
});

it('zArray sets z[0] to the full length', () => {
  // Broken version: the z[0] = 0 convention.
  assert.equal(zArray('aaa')[0], 3);
});

it('zSearch needs no separator: a "$" in the text is fine', () => {
  // Broken version: pattern + "$" + text matched across the separator when the text held "$".
  assert.deepEqual(zSearch('a$b$', '$'), [1, 3]);
  assert.deepEqual(zSearch('$$', '$$'), [0]);
});

it('manacher handles even-length palindromes ("cbbd")', () => {
  // Broken version: only odd centres returned "c".
  assert.equal(manacher('cbbd'), 'bb');
});

it('manacher returns the leftmost palindrome on ties ("babad")', () => {
  // Broken version: `>=` kept the later "aba".
  assert.equal(manacher('babad'), 'bab');
});
