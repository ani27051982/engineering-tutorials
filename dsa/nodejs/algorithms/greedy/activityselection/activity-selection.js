/**
 * Activity selection: the largest set of non-overlapping activities, greedily by finish time.
 *
 * @module algorithms/greedy/activityselection/activity-selection
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Picks a maximum number of mutually compatible activities and returns their ORIGINAL
 * indices (0-based) in pick order, which is increasing finish time.
 *
 * Two activities are compatible when the later one starts at or after the earlier one
 * finishes (`start >= finish`: touching is allowed). Zero-length and negative times are fine.
 *
 * Why the greedy is optimal (exchange argument): the activity that finishes first leaves the
 * most room for the rest; any optimal schedule can swap its first activity for it without
 * creating an overlap. Repeating the argument on what remains proves the whole pick optimal.
 *
 * Order: indices sorted by `(finish, start, index)` ascending, so the pick is unique; then take
 * every activity whose start is `>=` the last chosen finish.
 *
 * Time O(n log n) for the sort, space O(n). Does not mutate the input.
 * @param {ReadonlyArray<readonly [number, number]>} activities `[start, finish]` pairs
 * @returns {number[]} chosen indices into `activities`, in pick order; `[]` for no activities
 * @throws {RangeError} if any activity has `start > finish`
 */
export function activitySelection(activities) {
  activities.forEach(([start, finish], i) => {
    if (start > finish) throw new RangeError(`activity ${i} starts after it finishes: [${start}, ${finish}]`);
  });
  const order = activities.map((_, i) => i).sort((i, j) => (
    activities[i][1] - activities[j][1] || activities[i][0] - activities[j][0] || i - j
  ));
  /** @type {number[]} */
  const chosen = [];
  let lastFinish = -Infinity; // the first activity is always compatible
  for (const i of order) {
    const [start, finish] = activities[i];
    if (start >= lastFinish) {
      chosen.push(i);
      lastFinish = finish;
    }
  }
  return chosen;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link activitySelection}: the classic schedule, touching activities,
 * no activities and the error for an activity that ends before it starts.
 *
 * Run from `dsa/nodejs`: `node algorithms/greedy/activityselection/activity-selection.js`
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

  console.log('== Activity selection ==');
  const activities = [[1, 4], [3, 5], [0, 6], [5, 7], [3, 9], [5, 9], [6, 10], [8, 11], [8, 12], [2, 14], [12, 16]];
  // Always take the activity that FINISHES first: it leaves the most room for the rest.
  const picked = activitySelection(activities);
  console.log(`activitySelection(11 activities) -> indices ${show(picked)}`);
  console.log(`  chosen [start, finish] -> ${show(picked.map((i) => activities[i]))}`);
  // Touching is allowed: [1, 2] then [2, 3] do not overlap.
  run('activitySelection([[1, 2], [2, 3], [3, 4]]) (touching)', () => activitySelection([[1, 2], [2, 3], [3, 4]]));
  run('edge case: no activities', () => activitySelection([]));
  run('error: [5, 3] starts after it finishes', () => activitySelection([[1, 2], [5, 3]]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
