/**
 * One error type for the whole lesson, carrying the HTTP status it maps to,
 * plus deterministic helpers (ids, a seeded PRNG).
 * @module errors
 *
 * @author Animesh Kumar Dubey
 */

/** An error that maps to an HTTP status. */
export class StorageError extends Error {
  /**
   * @param {number} status HTTP status (400, 403, 404, 409...)
   * @param {string} message safe to show to the client
   */
  constructor(status, message) {
    super(message);
    this.name = 'StorageError';
    this.status = status;
  }
}

/**
 * Builds an ID source that returns `<prefix>1`, `<prefix>2`, ...
 * @param {string} prefix
 * @returns {() => string}
 */
export function counterIds(prefix) {
  let n = 0;
  return () => `${prefix}${++n}`;
}

/**
 * mulberry32: a tiny seeded PRNG for reproducible test data.
 * @param {number} seed
 * @returns {() => number} uniform floats in [0, 1)
 */
export function mulberry32(seed) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/**
 * Reproducible pseudo-random bytes.
 * @param {number} length
 * @param {number} seed
 * @returns {Buffer}
 */
export function randomBytes(length, seed) {
  const rand = mulberry32(seed);
  const buf = Buffer.alloc(length);
  for (let i = 0; i < length; i++) buf[i] = Math.floor(rand() * 256);
  return buf;
}
