// Integration: the four string-matching algorithms (naive, KMP, Rabin-Karp, Z) agree with each
// other and with a String.prototype.indexOf scan on seeded random strings. A small alphabet makes
// repeats and overlapping matches common, which is where the clever algorithms usually break.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { naiveSearch } from '../../algorithms/stringmatching/naive/naive-search.js';
import { kmpSearch, prefixFunction } from '../../algorithms/stringmatching/kmp/kmp.js';
import { rabinKarpSearch } from '../../algorithms/stringmatching/rabinkarp/rabin-karp.js';
import { zArray, zSearch } from '../../algorithms/stringmatching/zalgorithm/z-algorithm.js';
import { manacher } from '../../algorithms/stringmatching/manacher/manacher.js';
import { mulberry32, randomInt } from '../helpers/random.js';

/** @returns {string} random string over the first `alphabet` letters */
function randomString(random, length, alphabet) {
  return Array.from({ length }, () => String.fromCharCode(97 + randomInt(random, 0, alphabet - 1))).join('');
}

/** Every start of `pattern` in `text`, overlapping, via indexOf. */
function indexOfAll(text, pattern) {
  const out = [];
  for (let i = text.indexOf(pattern); i !== -1; i = text.indexOf(pattern, i + 1)) out.push(i);
  return out;
}

describe('string matching algorithms agree', () => {
  it('naive, KMP, Rabin-Karp and Z return the same matches as indexOf', () => {
    const random = mulberry32(2024);
    for (let trial = 0; trial < 400; trial += 1) {
      const alphabet = randomInt(random, 1, 3);
      const text = randomString(random, randomInt(random, 0, 40), alphabet);
      const pattern = randomString(random, randomInt(random, 1, 5), alphabet);
      const expected = indexOfAll(text, pattern);
      const where = `text=${text} pattern=${pattern}`;
      assert.deepEqual(naiveSearch(text, pattern), expected, `naive ${where}`);
      assert.deepEqual(kmpSearch(text, pattern), expected, `kmp ${where}`);
      assert.deepEqual(rabinKarpSearch(text, pattern), expected, `rabin-karp ${where}`);
      assert.deepEqual(zSearch(text, pattern), expected, `z ${where}`);
    }
  });

  it('the prefix function and the Z-array describe the same borders', () => {
    // pi[i] = longest proper border of s[0..i]; it equals max over j <= i with j + z[j] > i of (i - j + 1).
    const random = mulberry32(7);
    for (let trial = 0; trial < 200; trial += 1) {
      const s = randomString(random, randomInt(random, 0, 30), 2);
      const pi = prefixFunction(s);
      const z = zArray(s);
      for (let i = 0; i < s.length; i += 1) {
        let fromZ = 0;
        for (let j = 1; j <= i; j += 1) if (j + z[j] > i) fromZ = Math.max(fromZ, i - j + 1);
        assert.equal(pi[i], fromZ, `s=${s} i=${i}`);
      }
    }
  });

  it('manacher matches a brute-force longest palindrome (leftmost on ties)', () => {
    const random = mulberry32(99);
    for (let trial = 0; trial < 300; trial += 1) {
      const s = randomString(random, randomInt(random, 0, 20), 3);
      let best = '';
      for (let i = 0; i < s.length; i += 1) {
        for (let j = i + 1; j <= s.length; j += 1) {
          const sub = s.slice(i, j);
          if (sub.length > best.length && sub === [...sub].reverse().join('')) best = sub;
        }
      }
      assert.equal(manacher(s), best, s);
    }
  });
});
