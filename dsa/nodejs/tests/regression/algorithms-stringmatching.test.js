// Regression: fixtures/regression/algorithms/stringmatching.json.
// Every one of the four search functions must pass every `search` case.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { naiveSearch } from '../../algorithms/stringmatching/naive/naive-search.js';
import { prefixFunction, kmpSearch } from '../../algorithms/stringmatching/kmp/kmp.js';
import { rabinKarpHash, rabinKarpSearch } from '../../algorithms/stringmatching/rabinkarp/rabin-karp.js';
import { zArray, zSearch } from '../../algorithms/stringmatching/zalgorithm/z-algorithm.js';
import { manacher } from '../../algorithms/stringmatching/manacher/manacher.js';

const fixture = loadFixture('algorithms/stringmatching.json');

/**
 * Runs `fn`, turning the lesson's documented error (RangeError) into the fixture value "error".
 * @param {() => unknown} fn
 * @returns {unknown}
 */
function outcome(fn) {
  try {
    return fn();
  } catch (error) {
    if (error instanceof RangeError) return 'error';
    throw error;
  }
}

const SEARCHES = { naiveSearch, kmpSearch, rabinKarpSearch, zSearch };

describe('fixture algorithms/stringmatching.json', () => {
  it('has every key', () => {
    for (const key of ['search', 'prefix_function', 'rabin_karp_hash', 'z_array', 'manacher']) assert.ok(fixture[key].length > 0, key);
  });
  for (const [name, search] of Object.entries(SEARCHES)) {
    for (const c of fixture.search) {
      it(`search via ${name}: ${c.name}`, () => assert.deepEqual(outcome(() => search(c.text, c.pattern)), c.expected));
    }
  }
  for (const c of fixture.prefix_function) {
    it(`prefix_function(${JSON.stringify(c.pattern)})`, () => assert.deepEqual(prefixFunction(c.pattern), c.expected));
  }
  for (const c of fixture.rabin_karp_hash) {
    it(`rabin_karp_hash(${JSON.stringify(c.text)})`, () => assert.equal(rabinKarpHash(c.text), c.expected));
  }
  for (const c of fixture.z_array) {
    it(`z_array(${JSON.stringify(c.text)})`, () => assert.deepEqual(zArray(c.text), c.expected));
  }
  for (const c of fixture.manacher) {
    it(`manacher(${JSON.stringify(c.text)})`, () => assert.equal(manacher(c.text), c.expected));
  }
});
