/**
 * Unit tests for base62.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ALPHABET, decode, encode, isValid } from '../../src/base62.js';

describe('base62', () => {
  it('encodes small numbers digit by digit', () => {
    assert.equal(encode(0), '0');
    assert.equal(encode(9), '9');
    assert.equal(encode(10), 'a');
    assert.equal(encode(61), 'Z');
    assert.equal(encode(62), '10');
    assert.equal(encode(3843), 'ZZ'); // 62^2 - 1
  });

  it('round-trips numbers and BigInts', () => {
    for (const n of [0n, 1n, 61n, 62n, 123456789n, 2n ** 53n + 1n, 2n ** 64n - 1n]) {
      assert.equal(decode(encode(n)), n);
    }
    assert.equal(decode(encode(1_000_000)), 1_000_000n);
  });

  it('fits a 64-bit value in 11 characters', () => {
    assert.equal(encode(2n ** 64n - 1n).length, 11);
  });

  it('rejects negative, fractional and unsafe numbers', () => {
    assert.throws(() => encode(-1), RangeError);
    assert.throws(() => encode(-1n), RangeError);
    assert.throws(() => encode(1.5), RangeError);
    assert.throws(() => encode(2 ** 60), RangeError);
  });

  it('rejects empty strings and characters outside the alphabet', () => {
    assert.throws(() => decode(''), TypeError);
    assert.throws(() => decode('ab-c'), TypeError);
    assert.throws(() => decode('é'), TypeError);
  });

  it('validates codes', () => {
    assert.ok(isValid('abc123'));
    assert.ok(!isValid(''));
    assert.ok(!isValid('has space'));
    assert.ok(!isValid('a'.repeat(12)));
    assert.equal(ALPHABET.length, 62);
    assert.equal(new Set(ALPHABET).size, 62);
  });
});
