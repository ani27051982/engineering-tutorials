/**
 * Rate monitors and circuit breakers on any clock.
 *
 * `RateMonitor` keeps a sliding window of one-second buckets of good and
 * bad outcomes and a slow baseline (an exponentially weighted average of
 * the bad ratio of quiet seconds). It fires when the window has enough
 * samples and its bad ratio is above `max(floor, factor * baseline)`:
 * "the DLQ rate is ten times what it usually is", not "the DLQ is not
 * empty". This is the DLQ storm alert.
 *
 * `Breaker` uses a monitor to trip. Open: the pipeline stops taking new
 * messages (they wait in the log, which is the cheapest place for them).
 * After the cool-down it goes half-open and lets `probe` messages through;
 * if their bad ratio is still above the limit it opens again with twice
 * the cool-down (capped), otherwise it closes. Two breakers use it:
 *
 *   storm       bad = dead letters a pause can fix (unknown errors from our
 *               own code, transient errors that ran out of tiers); poison
 *               input is alerted on but never pauses (pausing does not fix
 *               a producer).
 *   downstream  bad = a transient failure of a downstream call (503,
 *               timeout); trips only when most calls fail (a full outage),
 *               so a partial outage keeps flowing through the retry tiers.
 * @module breaker
 *
 * Author: Animesh Kumar Dubey
 */

/** A sliding window of bad and good outcomes, with a baseline. */
export class RateMonitor {
  /**
   * @param {object} o
   * @param {{now(): number}} o.clock
   * @param {number} [o.windowMs] sliding window length
   * @param {number} [o.bucketMs]
   * @param {number} [o.minCount] samples in the window before it may fire
   * @param {number} [o.minBad] bad samples in the window before it may fire
   * @param {number} [o.floor] lowest bad ratio that fires
   * @param {number} [o.factor] times the baseline that fires (0: floor only)
   * @param {number} [o.alpha] baseline weight of each quiet bucket
   */
  constructor({ clock, windowMs = 10_000, bucketMs = 1000, minCount = 50, minBad = 10, floor = 0.02, factor = 10, alpha = 0.05 }) {
    Object.assign(this, { clock, windowMs, bucketMs, minCount, minBad, floor, factor, alpha });
    this.n = Math.ceil(windowMs / bucketMs);
    this.buckets = Array.from({ length: this.n }, () => ({ id: -1, good: 0, bad: 0 }));
    this.baseline = 0;
  }

  #bucket(id) {
    const b = this.buckets[((id % this.n) + this.n) % this.n];
    if (b.id !== id) {
      // A bucket being reused updates the baseline, but only if it was quiet,
      // so a storm never teaches the monitor that storms are normal.
      const t = b.good + b.bad;
      if (b.id >= 0 && t > 0 && b.bad / t <= this.limit()) this.baseline = (1 - this.alpha) * this.baseline + this.alpha * (b.bad / t);
      b.id = id;
      b.good = 0;
      b.bad = 0;
    }
    return b;
  }

  /** @param {boolean} bad */
  record(bad) {
    const id = Math.floor(this.clock.now() / this.bucketMs);
    const b = this.#bucket(id);
    if (bad) b.bad++;
    else b.good++;
  }

  /** @returns {{good: number, bad: number, total: number, ratio: number}} */
  window() {
    const id = Math.floor(this.clock.now() / this.bucketMs);
    let good = 0;
    let bad = 0;
    for (const b of this.buckets) {
      if (b.id > id - this.n && b.id <= id) {
        good += b.good;
        bad += b.bad;
      }
    }
    const total = good + bad;
    return { good, bad, total, ratio: total === 0 ? 0 : bad / total };
  }

  /** The bad ratio above which it fires. */
  limit() {
    return Math.max(this.floor, this.factor * this.baseline);
  }

  /** @returns {boolean} */
  firing() {
    const w = this.window();
    return w.total >= this.minCount && w.bad >= this.minBad && w.ratio > this.limit();
  }
}

export const STATE_CODE = Object.freeze({ closed: 0, open: 1, half_open: 2 });

/** A circuit breaker over a RateMonitor. */
export class Breaker {
  /**
   * @param {object} o
   * @param {string} o.name
   * @param {object} o.clock
   * @param {RateMonitor} o.monitor
   * @param {number} [o.cooldownMs]
   * @param {number} [o.maxCooldownMs]
   * @param {number} [o.probe] messages let through when half-open
   * @param {(state: string, breaker: Breaker) => void} [o.onChange]
   */
  constructor({ name, clock, monitor, cooldownMs = 30_000, maxCooldownMs = 240_000, probe = 50, onChange = () => {} }) {
    Object.assign(this, { name, clock, monitor, cooldownMs, maxCooldownMs, probe, onChange });
    this.state = 'closed';
    this.currentCooldown = cooldownMs;
    this.budget = 0;
    this.probeGood = 0;
    this.probeBad = 0;
    this.timer = null;
    this.transitions = []; // {at, from, to, ratio}
    this.stats = { opened: 0 };
  }

  #go(to, ratio) {
    const from = this.state;
    this.state = to;
    this.transitions.push({ at: this.clock.now(), from, to, ratio: Math.round(ratio * 10_000) / 10_000 });
    if (to === 'open') {
      this.stats.opened++;
      this.timer = this.clock.after(this.currentCooldown, () => {
        this.timer = null;
        this.budget = this.probe;
        this.probeGood = 0;
        this.probeBad = 0;
        this.#go('half_open', 0);
      });
    }
    this.onChange(to, this);
  }

  /** @param {boolean} bad an outcome */
  record(bad) {
    if (this.state === 'half_open') {
      if (bad) this.probeBad++;
      else this.probeGood++;
      const n = this.probeGood + this.probeBad;
      if (n >= this.probe) {
        const ratio = this.probeBad / n;
        if (ratio > this.monitor.limit()) {
          this.currentCooldown = Math.min(this.maxCooldownMs, this.currentCooldown * 2);
          this.#go('open', ratio);
        } else {
          this.currentCooldown = this.cooldownMs;
          // Forget the window that tripped it, so it does not trip again at once.
          for (const b of this.monitor.buckets) b.id = -1;
          this.#go('closed', ratio);
        }
      }
      return;
    }
    this.monitor.record(bad);
    if (this.state === 'closed' && bad && this.monitor.firing()) this.#go('open', this.monitor.window().ratio);
  }

  /**
   * May one more message start? Closed: yes. Open: no. Half-open: while
   * the probe budget lasts.
   * @param {boolean} [spend] spend a probe token
   */
  allow(spend = true) {
    if (this.state === 'closed') return true;
    if (this.state === 'open') return false;
    if (this.budget <= 0) return false;
    if (spend) this.budget--;
    return true;
  }

  /** Stops the timer (shutdown). */
  stop() {
    if (this.timer) this.clock.cancel(this.timer);
    this.timer = null;
  }
}
