/**
 * Double-ended queue (deque) on a circular buffer.
 *
 * Same idea as the tutorial `Queue`, extended to both ends: a fixed-length
 * `buffer`, the slot `head` of the front element and a `count`. Element `i`
 * (0 = front) lives at `buffer[(head + i) mod capacity]`.
 *
 * - `pushBack` writes at `(head + count) mod capacity`.
 * - `pushFront` moves `head` one slot BACK: `head = (head - 1) floor-mod capacity`.
 *   JavaScript's `%` keeps the sign of the dividend (`-1 % 4 === -1`), so we add
 *   `capacity` before taking the remainder; otherwise `head` becomes -1 and the
 *   element is written to a non-existent slot.
 * - `popBack` reads the LAST element at `(head + count - 1) mod capacity`.
 *
 * When a push finds the buffer full, it doubles. The contents may be wrapped,
 * so growing UNROLLS them in logical order into slots `0 .. count-1` and resets
 * `head` to 0. Capacity starts at 4 and never shrinks.
 *
 * Invariants: `0 <= count <= capacity`, `0 <= head < capacity`.
 *
 * @module datastructures/queue/deque
 *
 * @author Animesh Kumar Dubey
 */
import { EmptyCollectionError } from '../errors.js';

/** Capacity of a brand-new deque. */
export const INITIAL_DEQUE_CAPACITY = 4;

/**
 * Floored modulo: the result is always in `[0, m)`, also for negative `a`.
 * @param {number} a
 * @param {number} m positive modulus
 * @returns {number}
 */
const floorMod = (a, m) => ((a % m) + m) % m;

/**
 * Double-ended queue on a growable circular buffer.
 *
 * | operation                                          | time            |
 * |----------------------------------------------------|-----------------|
 * | pushFront / pushBack                               | O(1) amortized  |
 * | popFront / popBack / peekFront / peekBack / get    | O(1)            |
 * | size / isEmpty / capacity                          | O(1)            |
 * | toList                                             | O(n)            |
 *
 * @template T
 */
export class Deque {
  /** @type {Array<T|undefined>} */
  #buffer = new Array(INITIAL_DEQUE_CAPACITY);
  #head = 0;
  #count = 0;

  /**
   * Adds `value` in front of the first element. O(1) amortized.
   * @param {T} value
   * @returns {void}
   */
  pushFront(value) {
    if (this.#count === this.#buffer.length) this.#grow();
    this.#head = floorMod(this.#head - 1, this.#buffer.length);
    this.#buffer[this.#head] = value;
    this.#count += 1;
  }

  /**
   * Adds `value` after the last element. O(1) amortized.
   * @param {T} value
   * @returns {void}
   */
  pushBack(value) {
    if (this.#count === this.#buffer.length) this.#grow();
    this.#buffer[this.#slot(this.#count)] = value;
    this.#count += 1;
  }

  /**
   * Removes and returns the front value. O(1).
   * @returns {T}
   * @throws {EmptyCollectionError} if the deque is empty
   */
  popFront() {
    this.#requireNotEmpty('popFront');
    const value = /** @type {T} */ (this.#buffer[this.#head]);
    this.#buffer[this.#head] = undefined; // let the GC reclaim it
    this.#head = (this.#head + 1) % this.#buffer.length;
    this.#count -= 1;
    return value;
  }

  /**
   * Removes and returns the back value, found at `(head + count - 1) mod capacity`. O(1).
   * @returns {T}
   * @throws {EmptyCollectionError} if the deque is empty
   */
  popBack() {
    this.#requireNotEmpty('popBack');
    const slot = this.#slot(this.#count - 1);
    const value = /** @type {T} */ (this.#buffer[slot]);
    this.#buffer[slot] = undefined;
    this.#count -= 1;
    return value;
  }

  /**
   * Front value, not removed. O(1).
   * @returns {T}
   * @throws {EmptyCollectionError} if the deque is empty
   */
  peekFront() {
    this.#requireNotEmpty('peekFront');
    return /** @type {T} */ (this.#buffer[this.#head]);
  }

  /**
   * Back value, not removed. O(1).
   * @returns {T}
   * @throws {EmptyCollectionError} if the deque is empty
   */
  peekBack() {
    this.#requireNotEmpty('peekBack');
    return /** @type {T} */ (this.#buffer[this.#slot(this.#count - 1)]);
  }

  /**
   * The `index`-th value from the front. O(1): random access is the big win of
   * a buffer-based deque over a linked one.
   * @param {number} index
   * @returns {T}
   * @throws {RangeError} unless `0 <= index < size`
   */
  get(index) {
    if (!Number.isInteger(index) || index < 0 || index >= this.#count) {
      throw new RangeError(`index ${index} out of range [0, ${this.#count})`);
    }
    return /** @type {T} */ (this.#buffer[this.#slot(index)]);
  }

  /**
   * Number of stored values. O(1).
   * @returns {number}
   */
  size() {
    return this.#count;
  }

  /**
   * True when the deque holds nothing. O(1).
   * @returns {boolean}
   */
  isEmpty() {
    return this.#count === 0;
  }

  /**
   * Current buffer length (exposed for teaching and tests). O(1).
   * @returns {number}
   */
  capacity() {
    return this.#buffer.length;
  }

  /**
   * Values from front to back as a plain array. O(n).
   * @returns {T[]}
   */
  toList() {
    const out = [];
    for (let i = 0; i < this.#count; i += 1) out.push(/** @type {T} */ (this.#buffer[this.#slot(i)]));
    return out;
  }

  /**
   * Buffer slot of logical position `i` (0 = front).
   * @param {number} i
   * @returns {number}
   */
  #slot(i) {
    return (this.#head + i) % this.#buffer.length;
  }

  /** Doubles the buffer and unrolls the (possibly wrapped) contents to start at slot 0. O(n). */
  #grow() {
    const bigger = new Array(this.#buffer.length * 2);
    for (let i = 0; i < this.#count; i += 1) bigger[i] = this.#buffer[this.#slot(i)];
    this.#buffer = bigger;
    this.#head = 0;
  }

  /** @param {string} operation */
  #requireNotEmpty(operation) {
    if (this.#count === 0) throw new EmptyCollectionError(`${operation} on an empty deque`);
  }
}
