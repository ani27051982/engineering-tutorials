/**
 * Job sequencing with deadlines: unit-time jobs, most profitable first, each in the latest free slot.
 *
 * @module algorithms/greedy/jobsequencing/job-sequencing
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @typedef {object} JobSchedule
 * @property {number} profit total profit of the scheduled jobs (the maximum possible)
 * @property {number} count number of scheduled jobs
 * @property {string[]} schedule job ids in slot order (empty slots omitted)
 */

/**
 * Schedules unit-time jobs `[id, deadline, profit]` to maximise profit. Slot `t`
 * (t = 1 .. max deadline) runs during `(t-1, t]` and can hold a job whose `deadline >= t`.
 *
 * Greedy: jobs by profit descending (ties: input order); place each one in the LATEST free slot
 * `t <= deadline`, or skip it if none is free. Using the latest slot keeps earlier slots open for
 * jobs with tighter deadlines; taking the most profitable job first is safe because any schedule
 * that skips it for a cheaper one can swap them.
 *
 * Time O(n log n + n·D) with this simple backwards slot scan (D = max deadline); a disjoint-set
 * "next free slot" structure brings the scan down to near O(n). Space O(n + D).
 * @param {ReadonlyArray<readonly [string, number, number]>} jobs `[id, deadline >= 1, profit >= 0]`
 * @returns {JobSchedule}
 * @throws {RangeError} if a deadline is < 1 or a profit is < 0
 */
export function jobSequencing(jobs) {
  for (const [id, deadline, profit] of jobs) {
    if (deadline < 1) throw new RangeError(`job ${id}: deadline must be >= 1, got ${deadline}`);
    if (profit < 0) throw new RangeError(`job ${id}: profit must be >= 0, got ${profit}`);
  }
  const maxDeadline = jobs.reduce((max, [, deadline]) => Math.max(max, deadline), 0);
  // Index 0 is unused so that slot t is slots[t] and deadline 1 maps to slot 1.
  /** @type {Array<number | null>} */
  const slots = new Array(maxDeadline + 1).fill(null);
  const order = jobs.map((_, i) => i).sort((i, j) => jobs[j][2] - jobs[i][2] || i - j);
  for (const i of order) {
    for (let t = jobs[i][1]; t >= 1; t -= 1) {
      if (slots[t] === null) {
        slots[t] = i;
        break;
      }
    }
  }
  const filled = /** @type {number[]} */ (slots.slice(1).filter((i) => i !== null));
  return {
    profit: filled.reduce((sum, i) => sum + jobs[i][2], 0),
    count: filled.length,
    schedule: filled.map((i) => jobs[i][0]),
  };
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link jobSequencing}: unit-time jobs with deadlines, a job that does not
 * fit, no jobs and the errors for an invalid deadline or profit.
 *
 * Run from `dsa/nodejs`: `node algorithms/greedy/jobsequencing/job-sequencing.js`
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

  console.log('== Job sequencing with deadlines ==');
  const jobs = [['a', 2, 100], ['b', 1, 19], ['c', 2, 27], ['d', 1, 25], ['e', 3, 15]];
  console.log(`jobs [id, deadline, profit] -> ${show(jobs)}`);
  // Most profitable first, each in the LATEST free slot before its deadline: a -> slot 2,
  // c -> slot 1, d and b find no slot, e -> slot 3.
  run('jobSequencing(jobs)', () => jobSequencing(jobs));
  run('edge case: no jobs', () => jobSequencing([]));
  run('error: deadline 0', () => jobSequencing([['x', 0, 10]]));
  run('error: negative profit', () => jobSequencing([['x', 1, -5]]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
