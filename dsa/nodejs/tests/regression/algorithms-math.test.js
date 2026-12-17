// Regression: fixtures/regression/algorithms/math.json.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { gcd, lcm } from '../../algorithms/math/gcdlcm/gcd-lcm.js';
import { sieve } from '../../algorithms/math/sieve/sieve.js';
import { fastPower } from '../../algorithms/math/fastpower/fast-power.js';
import { modInverse } from '../../algorithms/math/modularinverse/modular-inverse.js';

const fixture = loadFixture('algorithms/math.json');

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

describe('fixture algorithms/math.json', () => {
  it('has every key', () => {
    for (const key of ['gcd_lcm', 'sieve', 'fast_power', 'mod_inverse']) assert.ok(fixture[key].length > 0, key);
  });
  for (const c of fixture.gcd_lcm) {
    it(`gcd_lcm(${c.a}, ${c.b})`, () => {
      assert.equal(gcd(c.a, c.b), c.gcd);
      assert.equal(lcm(c.a, c.b), c.lcm);
    });
  }
  for (const c of fixture.sieve) {
    it(`sieve(${c.n})`, () => assert.deepEqual(sieve(c.n), c.expected));
  }
  for (const c of fixture.fast_power) {
    it(`fast_power(${c.base}, ${c.exp}, ${c.mod})`, () => assert.deepEqual(outcome(() => fastPower(c.base, c.exp, c.mod)), c.expected));
  }
  for (const c of fixture.mod_inverse) {
    it(`mod_inverse(${c.a}, ${c.m})`, () => assert.deepEqual(outcome(() => modInverse(c.a, c.m)), c.expected));
  }
});
