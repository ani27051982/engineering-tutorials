// Named regression tests for SEARCHING bugs that are easy to reintroduce.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { interpolationSearch } from '../../algorithms/searching/interpolationsearch/interpolation-search.js';
import { jumpSearch } from '../../algorithms/searching/jumpsearch/jump-search.js';
import { exponentialSearch } from '../../algorithms/searching/exponentialsearch/exponential-search.js';
import { lowerBound } from '../../algorithms/searching/binarysearch/binary-search.js';
import { integerSqrt } from '../../algorithms/searching/binarysearchonanswer/integer-sqrt.js';
import { shipWithinDays } from '../../algorithms/searching/binarysearchonanswer/ship-within-days.js';
import { minEatingSpeed } from '../../algorithms/searching/binarysearchonanswer/min-eating-speed.js';

it('interpolation_search_all_equal_divides_by_zero', () => {
  // Broken version: (target - a[lo]) * (hi - lo) / (a[hi] - a[lo]) with a[hi] === a[lo] → NaN index.
  assert.equal(interpolationSearch([7, 7, 7, 7, 7], 7), 0);
  assert.equal(interpolationSearch([7, 7, 7, 7, 7], 8), -1);
});

it('jump_search_returns_non_leftmost_duplicate', () => {
  // Broken version: jumps while a[end] (first of the NEXT block) < target and skips the leftmost copy.
  const sorted = [1, 2, 3, 5, 5, 5, 5, 5, 5]; // step 3: the 5s straddle the first block boundary
  assert.equal(jumpSearch(sorted, 5), 3);
  assert.equal(jumpSearch([0, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4], 4), 1);
});

it('exponential_search_skips_index_zero_or_last', () => {
  // Broken version: starts bound at 0 (never grows) or searches [bound/2, bound) and misses index n-1.
  assert.equal(exponentialSearch([3, 6, 9], 3), 0);
  const seventeen = Array.from({ length: 17 }, (_, i) => i * 3);
  assert.equal(exponentialSearch(seventeen, 48), 16);
});

it('integer_sqrt_mid_squared_overflows', () => {
  // Broken version: hi = n + 1 makes mid * mid exceed 2^53 and the comparison becomes inexact.
  assert.equal(integerSqrt(Number.MAX_SAFE_INTEGER), 94906265);
  assert.equal(integerSqrt(94906265 * 94906265), 94906265);
  assert.equal(integerSqrt(94906265 * 94906265 - 1), 94906264);
});

it('binary_search_mid_overflow', () => {
  // Broken version (typed languages): (lo + hi) / 2 overflows 32 bits. In JS `>>> 1` truncates
  // to 32 bits, so lowerBound must only ever see lo + hi < 2^32: check a virtual 2^31-element array.
  const length = 2 ** 31;
  const virtual = new Proxy({ length }, { get: (t, p) => (p === 'length' ? length : Number(p)) });
  assert.equal(lowerBound(/** @type {number[]} */ (/** @type {unknown} */ (virtual)), length - 5), length - 5);
});

it('ship_capacity_lower_bound_below_heaviest_package', () => {
  // Broken version: searching capacities from 1 lets the greedy count "ship" a 10 on a 5-ton ship.
  assert.equal(shipWithinDays([10], 1), 10);
  assert.equal(shipWithinDays([5, 5, 5], 3), 5);
});

it('koko_hours_float_ceil', () => {
  // Broken version: Math.ceil on a float quotient; the lesson uses (p + k - 1) / k in integers.
  assert.equal(minEatingSpeed([1_000_000_000], 2), 500_000_000);
  assert.equal(minEatingSpeed([999_999_999, 999_999_999], 10), 200_000_000);
});
