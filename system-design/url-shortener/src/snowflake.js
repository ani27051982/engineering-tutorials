/**
 * Snowflake-style 64-bit unique ID generator (Twitter, 2010).
 *
 *   0 | 41 bits: ms since custom epoch | 10 bits: worker id | 12 bits: sequence
 *
 * - 41 bits of milliseconds last 2^41 ms ≈ 69.7 years from the epoch.
 * - 10 bits give 1,024 generators (machines or processes) that never need
 *   to coordinate: uniqueness comes from the worker id, not a database.
 * - 12 bits allow 4,096 IDs per millisecond per worker (≈4M/s).
 *
 * IDs are roughly time-ordered, which keeps database indexes append-only.
 * The trade-off for a URL shortener: codes are guessable and reveal the
 * creation time. If that matters, encrypt the ID with a small block cipher
 * (or shuffle the bits) before base62-encoding it.
 * @module snowflake
 *
 * @author Animesh Kumar Dubey
 */

import { systemClock } from './clock.js';

/** 2026-01-01T00:00:00Z: a recent epoch keeps early IDs (and codes) short. */
export const DEFAULT_EPOCH_MS = 1767225600000;
export const WORKER_BITS = 10n;
export const SEQUENCE_BITS = 12n;
export const MAX_WORKER_ID = (1 << Number(WORKER_BITS)) - 1; // 1023
export const MAX_SEQUENCE = (1 << Number(SEQUENCE_BITS)) - 1; // 4095

/** Thrown when the clock moves backwards: continuing could repeat IDs. */
export class ClockMovedBackwardsError extends Error {
  /**
   * @param {number} lastMs the last timestamp used
   * @param {number} nowMs the earlier time the clock now reports
   */
  constructor(lastMs, nowMs) {
    super(`clock moved backwards by ${lastMs - nowMs} ms; refusing to generate IDs`);
    this.name = 'ClockMovedBackwardsError';
  }
}

/** Generates unique, roughly time-ordered 64-bit IDs as BigInt. */
export class SnowflakeGenerator {
  /**
   * @param {object} options
   * @param {number} options.workerId 0..1023, unique per running generator
   * @param {{now(): number}} [options.clock] source of time in ms
   * @param {number} [options.epochMs] custom epoch in ms
   * @param {number} [options.maxSpins] how many times to re-read the clock
   *   while waiting for the next millisecond after the sequence overflows.
   *   Infinity in production; tests set a small number so a frozen clock
   *   fails loudly instead of hanging.
   */
  constructor({ workerId, clock = systemClock, epochMs = DEFAULT_EPOCH_MS, maxSpins = Infinity }) {
    if (!Number.isInteger(workerId) || workerId < 0 || workerId > MAX_WORKER_ID) {
      throw new RangeError(`workerId must be an integer in 0..${MAX_WORKER_ID}`);
    }
    this.workerId = BigInt(workerId);
    this.clock = clock;
    this.epochMs = epochMs;
    this.maxSpins = maxSpins;
    this.lastMs = -1;
    this.sequence = 0;
  }

  /**
   * Returns the next ID.
   * @returns {bigint}
   * @throws {ClockMovedBackwardsError} if the clock went backwards
   * @throws {RangeError} before the epoch, or after the 41-bit range ends
   */
  next() {
    let now = this.clock.now();
    if (now < this.lastMs) throw new ClockMovedBackwardsError(this.lastMs, now);
    let sequence = 0;
    if (now === this.lastMs) {
      sequence = this.sequence + 1;
      if (sequence > MAX_SEQUENCE) {
        // 4,096 IDs already issued this millisecond. Wrapping the sequence
        // without waiting would reissue the first ID of this millisecond.
        now = this.#waitForNextMillis(this.lastMs);
        sequence = 0;
      }
    }
    // Stored only now: if the wait threw, the state must still say "this
    // millisecond is used up", or the next call would start it again at 0.
    this.sequence = sequence;
    this.lastMs = now;
    const elapsed = BigInt(now - this.epochMs);
    if (elapsed < 0n) throw new RangeError('clock is before the generator epoch');
    if (elapsed >= 1n << 41n) throw new RangeError('41-bit timestamp exhausted (epoch + ~69 years)');
    return (elapsed << (WORKER_BITS + SEQUENCE_BITS)) | (this.workerId << SEQUENCE_BITS) | BigInt(this.sequence);
  }

  #waitForNextMillis(lastMs) {
    for (let spins = 0; spins < this.maxSpins; spins++) {
      const now = this.clock.now();
      if (now > lastMs) return now;
      if (now < lastMs) throw new ClockMovedBackwardsError(lastMs, now);
    }
    throw new Error('sequence exhausted and the clock did not advance');
  }
}

/**
 * Splits an ID back into its fields (handy for debugging and for tests).
 * @param {bigint} id
 * @param {number} [epochMs]
 * @returns {{timestampMs: number, workerId: number, sequence: number}}
 */
export function decompose(id, epochMs = DEFAULT_EPOCH_MS) {
  return {
    timestampMs: Number(id >> (WORKER_BITS + SEQUENCE_BITS)) + epochMs,
    workerId: Number((id >> SEQUENCE_BITS) & BigInt(MAX_WORKER_ID)),
    sequence: Number(id & BigInt(MAX_SEQUENCE)),
  };
}
