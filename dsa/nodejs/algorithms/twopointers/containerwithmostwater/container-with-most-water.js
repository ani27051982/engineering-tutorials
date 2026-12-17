/**
 * Container with most water: pointers from both ends, always move the shorter wall.
 *
 * @module algorithms/twopointers/containerwithmostwater/container-with-most-water
 *
 * @author Animesh Kumar Dubey
 */

/**
 * "Container with most water": max of `(j - i) * min(h[i], h[j])`.
 * Start with the widest container; the shorter wall limits the area, so moving
 * the TALLER wall inward can never help. Always move the shorter one.
 * Time O(n), space O(1).
 * @param {readonly number[]} heights non-negative numbers
 * @returns {number} 0 when fewer than two walls
 */
export function maxArea(heights) {
  let i = 0;
  let j = heights.length - 1;
  let best = 0;
  while (i < j) {
    best = Math.max(best, (j - i) * Math.min(heights[i], heights[j]));
    if (heights[i] < heights[j]) i += 1;
    else j -= 1;
  }
  return best;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link maxArea}: the classic nine walls, two walls, equal walls and the
 * input with fewer than two walls.
 *
 * Run from `dsa/nodejs`: `node algorithms/twopointers/containerwithmostwater/container-with-most-water.js`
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

  console.log('== Container with most water ==');
  const heights = [1, 8, 6, 2, 5, 4, 8, 3, 7];
  // Always move the SHORTER wall inward: moving the taller one can never give more water.
  run(`maxArea(${show(heights)})`, () => maxArea(heights));
  run('maxArea([1, 1]) (two walls)', () => maxArea([1, 1]));
  run('maxArea([4, 4, 4, 4])', () => maxArea([4, 4, 4, 4]));
  // There is no error path: fewer than two walls hold no water, so the answer is 0.
  run('edge case: one wall [5]', () => maxArea([5]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
