/**
 * Fractional knapsack: items may be split, so taking the best value per unit weight first is optimal.
 *
 * @module algorithms/greedy/fractionalknapsack/fractional-knapsack
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Maximum total value that fits in `capacity` when any fraction of an item may be taken.
 *
 * Greedy by value/weight ratio, highest first. Ratios are compared by cross-multiplication
 * (`v[i] * w[j]` vs `v[j] * w[i]`), which is exact for integers, instead of dividing (floats
 * could misorder nearly-equal ratios). Ties keep the lower index (the total does not depend on it).
 * Each item contributes `v * take / w` with `take = min(w, room)`; only the last item taken can
 * be partial.
 *
 * Why it is optimal: if some unit of weight in an optimal load had a lower ratio than a unit
 * left behind, swapping them would increase the value.
 *
 * Time O(n log n), space O(n). Does not mutate the inputs.
 * @param {readonly number[]} weights each > 0
 * @param {readonly number[]} values each >= 0, same length as `weights`
 * @param {number} capacity >= 0
 * @returns {number} the best total value (a float; 0 for no items or capacity 0)
 * @throws {RangeError} on a length mismatch, negative capacity, a weight <= 0 or a negative value
 */
export function fractionalKnapsack(weights, values, capacity) {
  if (weights.length !== values.length) {
    throw new RangeError(`weights and values differ in length: ${weights.length} vs ${values.length}`);
  }
  if (capacity < 0) throw new RangeError(`capacity must be >= 0, got ${capacity}`);
  for (const w of weights) if (w <= 0) throw new RangeError(`weights must be > 0, got ${w}`);
  for (const v of values) if (v < 0) throw new RangeError(`values must be >= 0, got ${v}`);

  const order = weights.map((_, i) => i).sort((i, j) => {
    const left = values[i] * weights[j];
    const right = values[j] * weights[i];
    if (left !== right) return right - left; // higher ratio first
    return i - j;
  });
  let total = 0;
  let room = capacity;
  for (const i of order) {
    if (room === 0) break;
    const take = Math.min(weights[i], room);
    total += (values[i] * take) / weights[i]; // a real division: fractions are the point
    room -= take;
  }
  return total;
}
