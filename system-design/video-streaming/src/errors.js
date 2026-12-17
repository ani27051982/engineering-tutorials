/**
 * One error type for the whole lesson, carrying the HTTP status it maps to,
 * plus a deterministic id source.
 * @module errors
 *
 * @author Animesh Kumar Dubey
 */

/** An error that maps to an HTTP status. */
export class VideoError extends Error {
  /**
   * @param {number} status HTTP status (400, 404, 409, 416...)
   * @param {string} message safe to show to the client
   */
  constructor(status, message) {
    super(message);
    this.name = 'VideoError';
    this.status = status;
  }
}

/**
 * Builds an ID source that returns `<prefix>1`, `<prefix>2`, ... so tests
 * and golden files see the same ids on every run.
 * @param {string} prefix
 * @returns {() => string}
 */
export function counterIds(prefix) {
  let n = 0;
  return () => `${prefix}${++n}`;
}

/**
 * FNV-1a, 32 bits: a tiny, well-known string hash. Used wherever the
 * simulation needs a "random-looking" but reproducible number derived from
 * a name (scene complexity of a segment, the bytes of a segment).
 * @param {string} s
 * @returns {number} unsigned 32-bit hash
 */
export function fnv1a(s) {
  let h = 0x811c9dc5;
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i);
    h = Math.imul(h, 0x01000193) >>> 0;
  }
  return h >>> 0;
}

/**
 * FNV-1a followed by the MurmurHash3 32-bit finaliser. FNV-1a alone barely
 * changes its high bits when only the last character changes ("v1#0" vs
 * "v1#1"), so neighbouring segments would get almost the same "random"
 * value; the finaliser spreads every input bit over the whole output.
 * @param {string} s
 * @returns {number} unsigned 32-bit hash
 */
export function hash32(s) {
  let h = fnv1a(s);
  h ^= h >>> 16;
  h = Math.imul(h, 0x85ebca6b);
  h ^= h >>> 13;
  h = Math.imul(h, 0xc2b2ae35);
  h ^= h >>> 16;
  return h >>> 0;
}

/**
 * mulberry32: a tiny seeded PRNG, so "random" traffic is identical on every
 * run and every machine.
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
