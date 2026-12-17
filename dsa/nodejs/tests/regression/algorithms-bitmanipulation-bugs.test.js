// Named regression tests for the bit-manipulation lessons. The test name says which bug; the
// comment says what the broken version did.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { countSetBits } from '../../algorithms/bitmanipulation/countsetbits/count-set-bits.js';
import { isPowerOfTwo } from '../../algorithms/bitmanipulation/poweroftwo/power-of-two.js';
import { singleNumber } from '../../algorithms/bitmanipulation/singlenumber/single-number.js';
import { bitmaskSubsets } from '../../algorithms/bitmanipulation/bitmasksubsets/bitmask-subsets.js';

it('countSetBits rejects negative input instead of looping forever', () => {
  // Broken version: `n >>= 1` on a negative number shifted the sign bit in forever.
  assert.throws(() => countSetBits(-1), RangeError);
  assert.throws(() => countSetBits(2 ** 31), RangeError); // would wrap to -2^31 in 32-bit ops
});

it('isPowerOfTwo says 0 is not a power of two', () => {
  // Broken version: n & (n - 1) === 0 alone is true for 0.
  assert.equal(isPowerOfTwo(0), false);
});

it('isPowerOfTwo parenthesises (n & (n - 1)) === 0', () => {
  // Broken version: `n & n - 1 === 0` is `n & ((n - 1) === 0)`, false for 2, 4, 8, ...
  assert.equal(isPowerOfTwo(2), true);
  assert.equal(isPowerOfTwo(1024), true);
  assert.equal(isPowerOfTwo(2 ** 30), true);
  assert.equal(isPowerOfTwo(-(2 ** 31)), false);
});

it('singleNumber starts the accumulator at 0, not at nums[0]', () => {
  // Broken version: acc = nums[0] then XOR over all values cancelled nums[0] itself.
  assert.equal(singleNumber([5]), 5);
  assert.equal(singleNumber([9, 3, 3]), 9);
});

it('bitmaskSubsets maps bit i to items[i] and includes the full set', () => {
  // Broken versions: bit n-1-i reversed the elements; `mask < 2^n - 1` dropped [1, 2, 3].
  const all = bitmaskSubsets([1, 2, 3]);
  assert.deepEqual(all[1], [1]);
  assert.deepEqual(all[3], [1, 2]);
  assert.deepEqual(all.at(-1), [1, 2, 3]);
  assert.equal(all.length, 8);
});
