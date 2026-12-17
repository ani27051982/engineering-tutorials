/**
 * Closest pair of points by divide and conquer, returning the exact SQUARED distance.
 *
 * @module algorithms/divideandconquer/closestpair/closest-pair
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @param {readonly number[]} p
 * @param {readonly number[]} q
 * @returns {number} squared Euclidean distance (exact for integer coordinates)
 */
function squaredDistance(p, q) {
  const dx = p[0] - q[0];
  const dy = p[1] - q[1];
  return dx * dx + dy * dy;
}

/**
 * Smallest **squared** Euclidean distance between two of the given points. Working with squares
 * keeps integer inputs exact (no `Math.sqrt`); take the root yourself if you need the distance.
 * Duplicate points give 0.
 *
 * 1. Sort the points by x (then y).
 * 2. `solve(lo, hi)`: with at most 3 points, compare every pair. Otherwise split at the middle
 *    index, solve both halves, `best` = the smaller answer.
 * 3. A closer pair can only straddle the split line within the **strip** of points with
 *    `(x - midX)^2 < best`. Scan the strip in y order, comparing each point only with followers
 *    while `(dy)^2 < best`; a packing argument shows that is at most a handful per point.
 * 4. Each call also returns its points merged by y (as in merge sort), so the strip is in y order
 *    without re-sorting, which keeps the total at O(n log n).
 *
 * Time O(n log n), space O(n). Does not mutate `points`.
 * @param {ReadonlyArray<readonly [number, number]>} points at least two `[x, y]` pairs
 * @returns {number}
 * @throws {RangeError} with fewer than two points
 */
export function closestPair(points) {
  if (points.length < 2) throw new RangeError(`need at least two points, got ${points.length}`);
  const pts = points.map(([x, y]) => [x, y]).sort((p, q) => p[0] - q[0] || p[1] - q[1]);

  /**
   * @param {number} lo inclusive
   * @param {number} hi exclusive; `hi - lo >= 2`
   * @returns {[number, number[][]]} best squared distance in `pts[lo..hi)`, and those points sorted by y
   */
  const solve = (lo, hi) => {
    if (hi - lo <= 3) {
      let best = Infinity;
      for (let i = lo; i < hi; i += 1) {
        for (let j = i + 1; j < hi; j += 1) best = Math.min(best, squaredDistance(pts[i], pts[j]));
      }
      return [best, pts.slice(lo, hi).sort((p, q) => p[1] - q[1])];
    }
    const mid = (lo + hi) >> 1;
    const midX = pts[mid][0];
    const [leftBest, leftByY] = solve(lo, mid);
    const [rightBest, rightByY] = solve(mid, hi);
    let best = Math.min(leftBest, rightBest);

    // Merge the two y-sorted halves (the merge step of merge sort).
    /** @type {number[][]} */
    const byY = [];
    let i = 0;
    let j = 0;
    while (i < leftByY.length || j < rightByY.length) {
      if (j >= rightByY.length || (i < leftByY.length && leftByY[i][1] <= rightByY[j][1])) byY.push(leftByY[i++]);
      else byY.push(rightByY[j++]);
    }

    // Only points closer to the split line than `best` can be part of a better straddling pair.
    const strip = byY.filter((p) => (p[0] - midX) ** 2 < best);
    for (let a = 0; a < strip.length; a += 1) {
      for (let b = a + 1; b < strip.length; b += 1) {
        if ((strip[b][1] - strip[a][1]) ** 2 >= best) break; // every later point is even further in y
        best = Math.min(best, squaredDistance(strip[a], strip[b]));
      }
    }
    return [best, byY];
  };
  return solve(0, pts.length)[0];
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link closestPair}: the squared distance of the closest pair among a few
 * points, duplicate points, exactly two points and the error for fewer than two.
 *
 * Run from `dsa/nodejs`: `node algorithms/divideandconquer/closestpair/closest-pair.js`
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

  console.log('== Closest pair of points ==');
  const points = [[2, 3], [12, 30], [40, 50], [5, 1], [12, 10], [3, 4]];
  // [2, 3] and [3, 4] are closest: dx = 1, dy = 1, squared distance 2 (distance sqrt(2)).
  const best = closestPair(points);
  console.log(`closestPair(${show(points)}) -> ${best} (distance ${Math.sqrt(best).toFixed(4)})`);
  run('duplicate points [1, 1] twice', () => closestPair([[1, 1], [5, 5], [1, 1]]));
  run('edge case: exactly two points [0, 0], [3, 4]', () => closestPair([[0, 0], [3, 4]]));
  run('error: one point', () => closestPair([[0, 0]]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
