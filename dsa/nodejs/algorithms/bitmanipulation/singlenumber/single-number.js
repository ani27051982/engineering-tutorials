/**
 * Single number: the one value that appears once when every other value appears twice, via XOR.
 *
 * @module algorithms/bitmanipulation/singlenumber/single-number
 *
 * @author Animesh Kumar Dubey
 */

/**
 * XOR of all values. Since `x ^ x = 0`, `x ^ 0 = x` and XOR is commutative and associative, every
 * pair cancels and only the lonely value survives, whatever the order.
 *
 * Precondition (not validated): every value appears exactly twice except one. On other inputs the
 * result is simply the XOR of everything. Negative 32-bit integers are fine.
 *
 * Time O(n), space O(1).
 * @param {readonly number[]} nums 32-bit integers
 * @returns {number}
 * @throws {RangeError} on an empty array (there is no single number)
 */
export function singleNumber(nums) {
  if (nums.length === 0) throw new RangeError('nums must not be empty');
  let acc = 0; // the XOR identity; starting at nums[0] would XOR it in twice
  for (const x of nums) acc ^= x;
  return acc;
}
