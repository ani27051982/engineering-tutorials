/**
 * Min-priority queue of `(priority, value)` pairs with FIFO order among equal
 * priorities.
 *
 * A binary heap is NOT stable: two entries with the same priority can come out
 * in either order, depending on the swaps that happened inside the array. To
 * make ties come out first-in-first-out we stamp every entry with a sequence
 * number from a per-queue counter (incremented on every push, never reset) and
 * order the heap by `(priority, sequence)`. All keys are now distinct, so the
 * order is fully determined.
 *
 * @module datastructures/heap/priority-queue
 *
 * @author Animesh Kumar Dubey
 */
import { BinaryHeap } from './binary-heap.js';

/**
 * @template V
 * @typedef {{ priority: number, sequence: number, value: V }} QueueEntry
 */

/**
 * Min-priority queue, FIFO among equal priorities.
 *
 * | operation          | time       |
 * |--------------------|------------|
 * | push / pop         | O(log n)   |
 * | peek / size        | O(1)       |
 * | drain              | O(n log n) |
 *
 * @template V
 */
export class PriorityQueue {
  /** @type {BinaryHeap<QueueEntry<V>>} */
  #heap = new BinaryHeap((a, b) => a.priority - b.priority || a.sequence - b.sequence);
  #nextSequence = 0;

  /**
   * Adds `value` with `priority` (smaller comes out first). O(log n).
   * @param {number} priority
   * @param {V} value
   * @returns {void}
   */
  push(priority, value) {
    this.#heap.push({ priority, sequence: this.#nextSequence, value });
    this.#nextSequence += 1;
  }

  /**
   * Removes the entry with the smallest priority (the oldest one on a tie). O(log n).
   * @returns {[number, V]} `[priority, value]`
   * @throws {import('../errors.js').EmptyCollectionError} if the queue is empty
   */
  pop() {
    const { priority, value } = this.#heap.pop();
    return [priority, value];
  }

  /**
   * The entry `pop()` would return, not removed. O(1).
   * @returns {[number, V]}
   * @throws {import('../errors.js').EmptyCollectionError} if the queue is empty
   */
  peek() {
    const { priority, value } = this.#heap.peek();
    return [priority, value];
  }

  /**
   * Pops everything in order. O(n log n).
   * @returns {Array<[number, V]>}
   */
  drain() {
    return this.#heap.drain().map(({ priority, value }) => [priority, value]);
  }

  /**
   * Number of queued entries. O(1).
   * @returns {number}
   */
  size() {
    return this.#heap.size();
  }

  /**
   * True when nothing is queued. O(1).
   * @returns {boolean}
   */
  isEmpty() {
    return this.#heap.isEmpty();
  }
}
