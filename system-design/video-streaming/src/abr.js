/**
 * Example 3: adaptive bitrate (ABR) selection.
 *
 * Before each segment the player picks a rendition. Too high and the
 * download takes longer than the segment lasts, the buffer drains and the
 * video stalls ("rebuffering", the thing viewers hate most). Too low and the
 * picture is needlessly blurry. Two signals drive the choice:
 *
 *   throughput  how fast recent segments downloaded. Measured per segment
 *               and smoothed with two exponentially weighted moving
 *               averages, a fast one and a slow one; the estimate is the
 *               *smaller* of the two, so a sudden drop is believed at once
 *               and a sudden spike only slowly (the approach Shaka Player
 *               documents for its bandwidth estimator).
 *   buffer      seconds of video downloaded but not yet played. A full
 *               buffer can absorb a slow download; an empty one cannot.
 *
 * Rules, in order:
 *   1. no measurement yet         -> start at the lowest rung (fast start);
 *   2. buffer below `panicBufferMs` -> lowest rung, stall avoidance first;
 *   3. target = highest rung whose advertised BANDWIDTH <= safety x estimate;
 *   4. going down: switch straight to the target;
 *      going up:   one rung at a time, and only with at least
 *                  `upSwitchBufferMs` buffered (avoids oscillating on noise).
 *
 * `simulateSession` plays a whole video against a throughput trace with
 * integer milliseconds, so its output can be pinned by a golden file.
 * @module abr
 *
 * @author Animesh Kumar Dubey
 */

/** Smooths per-segment throughput samples. */
export class ThroughputEstimator {
  /**
   * @param {{fastAlpha?: number, slowAlpha?: number}} [options] weights of the newest sample
   */
  constructor({ fastAlpha = 0.5, slowAlpha = 0.1 } = {}) {
    if (!(fastAlpha > 0 && fastAlpha <= 1 && slowAlpha > 0 && slowAlpha <= 1)) throw new RangeError('alphas must be in (0, 1]');
    this.fastAlpha = fastAlpha;
    this.slowAlpha = slowAlpha;
    this.fast = null;
    this.slow = null;
  }

  /**
   * Adds one measurement.
   * @param {number} kbps
   * @returns {void}
   */
  sample(kbps) {
    if (!(kbps > 0) || !Number.isFinite(kbps)) throw new RangeError('throughput sample must be a positive number');
    // The first sample seeds both averages; starting from 0 would make the
    // estimate tiny for many segments and pin the player to 240p.
    this.fast = this.fast === null ? kbps : this.fastAlpha * kbps + (1 - this.fastAlpha) * this.fast;
    this.slow = this.slow === null ? kbps : this.slowAlpha * kbps + (1 - this.slowAlpha) * this.slow;
  }

  /** @returns {number|null} the conservative estimate in kbps, or null before any sample */
  estimate() {
    return this.fast === null ? null : Math.min(this.fast, this.slow);
  }
}

/** Throughput- and buffer-based rendition chooser. */
export class AbrController {
  /**
   * @param {object} options
   * @param {{name: string, bandwidth: number}[]} options.renditions bandwidth in bits/s, any order
   * @param {number} [options.safety=0.85] use at most this share of the estimate
   * @param {number} [options.panicBufferMs=4000]
   * @param {number} [options.upSwitchBufferMs=10000]
   * @param {ThroughputEstimator} [options.estimator]
   */
  constructor({ renditions, safety = 0.85, panicBufferMs = 4000, upSwitchBufferMs = 10_000, estimator = new ThroughputEstimator() }) {
    if (!Array.isArray(renditions) || renditions.length === 0) throw new RangeError('at least one rendition is needed');
    this.renditions = [...renditions].sort((a, b) => a.bandwidth - b.bandwidth);
    Object.assign(this, { safety, panicBufferMs, upSwitchBufferMs, estimator });
  }

  /**
   * @param {{bufferMs: number, current: number|null}} state current = index of the last rung, null at start
   * @returns {number} index into `this.renditions`
   */
  choose({ bufferMs, current }) {
    const estimate = this.estimator.estimate();
    if (estimate === null || current === null) return 0;
    if (bufferMs < this.panicBufferMs) return 0;
    const budgetBps = this.safety * estimate * 1000;
    let target = 0;
    this.renditions.forEach((r, i) => {
      if (r.bandwidth <= budgetBps) target = i;
    });
    if (target < current) return target;
    if (target > current && bufferMs >= this.upSwitchBufferMs) return current + 1;
    return current;
  }
}

/**
 * Plays a video against a throughput trace.
 *
 * Model: segments download one after another. While a segment downloads
 * the buffer drains in real time (once playback has started); if it runs
 * dry, the player stalls until the download finishes. Playback starts when
 * `startupBufferMs` is buffered. The player stops fetching while the buffer
 * is full (`maxBufferMs`), which is why a long buffer does not mean
 * unlimited downloading.
 * @param {object} input
 * @param {{name: string, bandwidth: number, segments: {durationMs: number, bytes: number}[]}[]} input.renditions
 * @param {number[]} input.throughputKbps network rate while segment i downloads (the last value repeats)
 * @param {number} [input.startupBufferMs] default: one segment
 * @param {number} [input.maxBufferMs=30000]
 * @param {object} [input.abr] AbrController options (safety, panicBufferMs, upSwitchBufferMs)
 * @returns {{steps: object[], totals: object}}
 */
export function simulateSession({ renditions, throughputKbps, startupBufferMs, maxBufferMs = 30_000, abr = {} }) {
  const controller = new AbrController({ renditions, ...abr });
  const rungs = controller.renditions;
  const count = rungs[0].segments.length;
  const startup = startupBufferMs ?? rungs[0].segments[0].durationMs;
  let t = 0;
  let buffer = 0;
  let playing = false;
  let startupMs = null;
  let current = null;
  let stallMs = 0;
  let switches = 0;
  let bits = 0;
  let playedMs = 0;
  const steps = [];
  for (let i = 0; i < count; i++) {
    const segMs = rungs[0].segments[i].durationMs;
    // Buffer full: idle (playing) until this segment fits.
    if (playing && buffer + segMs > maxBufferMs) {
      const idle = buffer + segMs - maxBufferMs;
      buffer -= idle;
      t += idle;
    }
    const before = buffer;
    const estimate = controller.estimator.estimate();
    const choice = controller.choose({ bufferMs: buffer, current });
    if (current !== null && choice !== current) switches++;
    current = choice;
    const seg = rungs[choice].segments[i];
    const rate = throughputKbps[Math.min(i, throughputKbps.length - 1)];
    // kbps = bits per ms, so ms = bits / kbps; at least 1 ms.
    const downloadMs = Math.max(1, Math.round((seg.bytes * 8) / rate));
    let stall = 0;
    if (playing) {
      if (downloadMs > buffer) {
        stall = downloadMs - buffer;
        buffer = 0;
      } else buffer -= downloadMs;
    }
    t += downloadMs;
    buffer += segMs;
    if (!playing && buffer >= startup) {
      playing = true;
      startupMs = t;
    }
    stallMs += stall;
    bits += seg.bytes * 8;
    playedMs += segMs;
    controller.estimator.sample((seg.bytes * 8) / downloadMs);
    steps.push({
      segment: i, rendition: rungs[choice].name, estimateKbps: estimate === null ? null : Math.round(estimate),
      throughputKbps: rate, downloadMs, bufferBeforeMs: before, bufferAfterMs: buffer, stallMs: stall,
    });
  }
  return {
    steps,
    totals: {
      segments: count, startupMs, stallMs, switches,
      averageKbps: Math.round(bits / playedMs),
      renditionCounts: Object.fromEntries(rungs.map((r) => [r.name, steps.filter((s) => s.rendition === r.name).length])),
    },
  };
}
