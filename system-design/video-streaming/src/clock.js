/**
 * Clocks. Everything time-dependent in this lesson (upload and job
 * timestamps, the adaptive-bitrate simulation) reads time through a clock object with
 * a single `now()` method returning milliseconds since the Unix epoch, so
 * tests can control time exactly instead of sleeping.
 * @module clock
 *
 * @author Animesh Kumar Dubey
 */

/** The real wall clock. */
export const systemClock = Object.freeze({
  /** @returns {number} milliseconds since the Unix epoch */
  now: () => Date.now(),
});

/**
 * A clock that only moves when told to. Used by tests and by the golden
 * generator so their output is reproducible.
 */
export class ManualClock {
  /** @param {number} [startMs=0] initial time in ms since the epoch */
  constructor(startMs = 0) {
    this.ms = startMs;
  }

  /** @returns {number} the current time in ms */
  now() {
    return this.ms;
  }

  /**
   * Moves time forward (or backward, to simulate an NTP correction).
   * @param {number} ms
   */
  advance(ms) {
    this.ms += ms;
  }

  /** @param {number} ms absolute time to jump to */
  set(ms) {
    this.ms = ms;
  }
}
