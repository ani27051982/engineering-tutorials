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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link fractionalKnapsack}: the classic example where part of the last item
 * is taken, everything fits, capacity 0 and the errors for invalid input.
 *
 * Run from `dsa/nodejs`: `node algorithms/greedy/fractionalknapsack/fractional-knapsack.js`
 *
 * @returns {void}
 */
function main() {
  /** @param {unknown} v @returns {string} one-line, readable form of a demo value */
  const show = (v) =>
    Array.isArray(v)
      ? `[${v.map(show).join(', ')}]`
      : v !== null && typeof v === 'object'
        ? `{ ${Object.entries(v).map(([k, x]) => `${k}: ${show(x)}`).join(', ')} }`
        : typeof v === 'number' ? String(v) : (JSON.stringify(v) ?? String(v));
  /**
   * Prints `label -> result`, or `label -> error: <name>: <message>` when the call throws,
   * so the demo can show error paths without stopping.
   * @param {string} label
   * @param {() => unknown} fn
   */
  const run = (label, fn) => {
    try {
      console.log(`${label} -> ${show(fn())}`);
    } catch (err) {
      console.log(`${label} -> error: ${err instanceof Error ? `${err.name}: ${err.message}` : String(err)}`);
    }
  };

  console.log('== Fractional knapsack ==');
  // Ratios 6, 5, 4: take items 1 and 2 whole (30 kg), then 20/30 of item 3 = 80.
  run('fractionalKnapsack([10, 20, 30], [60, 100, 120], 50)', () =>
    fractionalKnapsack([10, 20, 30], [60, 100, 120], 50));
  run('everything fits: capacity 100', () => fractionalKnapsack([10, 20, 30], [60, 100, 120], 100));
  // Compare with the 0/1 knapsack (dynamicprogramming/knapsack): 220 there, 240 here.
  run('edge case: capacity 0', () => fractionalKnapsack([10], [60], 0));
  run('error: weight 0', () => fractionalKnapsack([0], [5], 10));
  run('error: 2 weights, 1 value', () => fractionalKnapsack([1, 2], [3], 5));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
