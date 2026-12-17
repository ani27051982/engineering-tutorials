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
