/**
 * First-in, first-out queue implemented as a circular buffer.
 *
 * State: a fixed-length `buffer`, the index `head` of the oldest element and a
 * `count`. The element number `k` (0 = oldest) lives at `(head + k) % capacity`,
 * so dequeuing just moves `head` forward: no element is ever shifted.
 *
 * When the buffer is full it doubles. The occupied region may be *wrapped*
 * (it runs to the end of the buffer and continues at index 0), so growing must
 * "unroll" it: copy the elements in queue order into slots `0 .. count-1` of the
 * new buffer and reset `head` to 0. Copying slot-by-slot at the same indices is
 * the bug this design guards against: the order would be scrambled.
 *
 * Invariants: `0 <= count <= capacity`, `0 <= head < capacity`.
 *
 * @module datastructures/queue/queue
 *
 * @author Animesh Kumar Dubey
 */
import { EmptyCollectionError } from '../errors.js';

/** Capacity of a brand-new queue. */
export const INITIAL_QUEUE_CAPACITY = 4;

/**
 * FIFO queue on a circular buffer.
 *
 * | operation                | time           |
 * |--------------------------|----------------|
 * | enqueue                  | O(1) amortized |
 * | dequeue / peek / size    | O(1)           |
 *
 * @template T
 */
export class Queue {
  /** @type {Array<T|undefined>} */
  #buffer = new Array(INITIAL_QUEUE_CAPACITY);
  #head = 0;
  #count = 0;

  /**
   * Adds `value` at the back.
   * @param {T} value
   * @returns {void}
   */
  enqueue(value) {
    if (this.#count === this.#buffer.length) this.#grow();
    const tailSlot = (this.#head + this.#count) % this.#buffer.length;
    this.#buffer[tailSlot] = value;
    this.#count += 1;
  }

  /**
   * Removes and returns the front (oldest) value.
   * @returns {T}
   * @throws {EmptyCollectionError} if the queue is empty
   */
  dequeue() {
    this.#requireNotEmpty('dequeue');
    const value = /** @type {T} */ (this.#buffer[this.#head]);
    this.#buffer[this.#head] = undefined; // let the GC reclaim it
    this.#head = (this.#head + 1) % this.#buffer.length;
    this.#count -= 1;
    return value;
  }

  /**
   * Returns the front value without removing it.
   * @returns {T}
   * @throws {EmptyCollectionError} if the queue is empty
   */
  peek() {
    this.#requireNotEmpty('peek');
    return /** @type {T} */ (this.#buffer[this.#head]);
  }

  /**
   * Number of queued values.
   * @returns {number}
   */
  size() {
    return this.#count;
  }

  /**
   * True when the queue holds nothing.
   * @returns {boolean}
   */
  isEmpty() {
    return this.#count === 0;
  }

  /**
   * Current buffer length (exposed for teaching and tests).
   * @returns {number}
   */
  capacity() {
    return this.#buffer.length;
  }

  /**
   * Values from front to back as a plain array (does not modify the queue). O(n).
   * @returns {T[]}
   */
  toList() {
    const out = [];
    for (let k = 0; k < this.#count; k += 1) {
      out.push(/** @type {T} */ (this.#buffer[(this.#head + k) % this.#buffer.length]));
    }
    return out;
  }

  /** Doubles the buffer and unrolls the (possibly wrapped) contents to start at 0. */
  #grow() {
    const bigger = new Array(this.#buffer.length * 2);
    for (let k = 0; k < this.#count; k += 1) {
      bigger[k] = this.#buffer[(this.#head + k) % this.#buffer.length];
    }
    this.#buffer = bigger;
    this.#head = 0;
  }

  /** @param {string} operation */
  #requireNotEmpty(operation) {
    if (this.#count === 0) throw new EmptyCollectionError(`${operation} on an empty queue`);
  }
}
