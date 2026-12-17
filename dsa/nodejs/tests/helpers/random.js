/**
 * Tiny seeded pseudo-random generator (mulberry32) so randomized tests are
 * reproducible: the same seed always yields the same inputs, so a failure can
 * be replayed. `Math.random()` cannot be seeded.
 *
 * @module tests/helpers/random
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Creates a generator returning floats in [0, 1).
 * @param {number} seed 32-bit integer seed
 * @returns {() => number}
 */
export function mulberry32(seed) {
  let state = seed >>> 0;
  return () => {
    state = (state + 0x6d2b79f5) >>> 0;
    let t = state;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/**
 * Random integer in `[min, max]` (inclusive) drawn from `random`.
 * @param {() => number} random
 * @param {number} min
 * @param {number} max
 * @returns {number}
 */
export function randomInt(random, min, max) {
  return min + Math.floor(random() * (max - min + 1));
}

/**
 * Array of `length` random integers in `[min, max]`.
 * @param {() => number} random
 * @param {number} length
 * @param {number} min
 * @param {number} max
 * @returns {number[]}
 */
export function randomInts(random, length, min, max) {
  return Array.from({ length }, () => randomInt(random, min, max));
}
