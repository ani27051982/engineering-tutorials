// Unit tests for algorithms/math/modularinverse.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { modInverse } from '../../../../../algorithms/math/modularinverse/modular-inverse.js';

describe('modInverse', () => {
  it('computes inverses', () => {
    assert.equal(modInverse(3, 11), 4);
    assert.equal(modInverse(10, 17), 12);
    assert.equal(modInverse(1, 2), 1);
  });
  it('reduces a negative or large a first', () => {
    assert.equal(modInverse(-3, 11), 7);
    assert.equal(modInverse(14, 11), 4);
  });
  it('satisfies a * x = 1 (mod m) for every unit of a composite modulus', () => {
    for (let a = 1; a < 36; a += 1) {
      if ([2, 3].some((p) => a % p === 0)) continue;
      const x = modInverse(a, 36);
      assert.ok(x >= 1 && x < 36);
      assert.equal((a * x) % 36, 1);
    }
  });
  it('throws RangeError when m < 2 or no inverse exists', () => {
    assert.throws(() => modInverse(5, 1), RangeError);
    assert.throws(() => modInverse(5, 0), RangeError);
    assert.throws(() => modInverse(2, 4), RangeError);
    assert.throws(() => modInverse(0, 5), RangeError);
  });
  it('is exact for moduli up to 2^53 - 1', () => {
    for (const m of [Number.MAX_SAFE_INTEGER, Number.MAX_SAFE_INTEGER - 2, 2 ** 52 + 1]) {
      for (const a of [-5, -3, -2, 2, 4, 1_000_003, m - 1]) {
        const x = modInverse(a, m);
        assert.ok(x >= 1 && x < m, `modInverse(${a}, ${m}) = ${x}`);
        // The check itself needs BigInt: a * x is far above 2^53.
        assert.equal(((BigInt(a) * BigInt(x)) % BigInt(m) + BigInt(m)) % BigInt(m), 1n, `modInverse(${a}, ${m}) = ${x}`);
      }
    }
    assert.throws(() => modInverse(3, 2 ** 53 + 2), RangeError);
  });
});
