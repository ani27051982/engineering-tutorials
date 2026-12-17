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
