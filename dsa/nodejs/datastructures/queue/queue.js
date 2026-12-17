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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link Queue} and the {@link Deque} variant in this folder: FIFO order, the
 * ring buffer wrapping and growing, both ends of the deque, and the errors on an empty queue.
 *
 * Run from `dsa/nodejs`: `node datastructures/queue/queue.js`
 *
 * @returns {Promise<void>}
 */
async function main() {
  // Loaded lazily so importing queue.js never loads the deque lesson.
  const { Deque } = await import('./deque.js');
  /** @param {unknown} v @returns {string} one-line, readable form of a demo value */
  const show = (v) =>
    Array.isArray(v)
      ? `[${v.map(show).join(', ')}]`
      : v !== null && typeof v === 'object'
        ? `{ ${Object.entries(v).map(([k, x]) => `${k}: ${show(x)}`).join(', ')} }`
        : typeof v === 'number' ? String(v) : (JSON.stringify(v) ?? String(v));
  /**
   * Prints `label -> result`, or `label -> error: <name>: <message>` when the call throws,
   * so the demo can show error paths without stopping.
   * @param {string} label
   * @param {() => unknown} fn
   */
  const run = (label, fn) => {
    try {
      console.log(`${label} -> ${show(fn())}`);
    } catch (err) {
      console.log(`${label} -> error: ${err instanceof Error ? `${err.name}: ${err.message}` : String(err)}`);
    }
  };

  console.log('== Queue (ring buffer) ==');
  const q = new Queue();
  for (const v of [1, 2, 3]) q.enqueue(v);
  console.log(`enqueue 1, 2, 3 -> ${show(q.toList())} (capacity ${q.capacity()})`);
  run('peek() (front)', () => q.peek());
  run('dequeue() (first in, first out)', () => q.dequeue());
  // The head has moved on: 4 takes the last slot, 5 wraps round to slot 0, and 6 finds the
  // ring full, so it grows by unrolling the ring into a fresh array in queue order.
  for (const v of [4, 5, 6]) q.enqueue(v);
  console.log(`enqueue 4, 5, 6 -> ${show(q.toList())} (size ${q.size()}, capacity ${q.capacity()})`);
  run('edge case: new Queue().isEmpty()', () => new Queue().isEmpty());
  run('dequeue() on an empty queue', () => new Queue().dequeue());

  console.log('== Deque (double-ended queue) ==');
  const d = new Deque();
  d.pushBack(2);
  d.pushBack(3);
  d.pushFront(1);
  d.pushFront(0);
  console.log(`pushBack 2, 3; pushFront 1, 0 -> ${show(d.toList())}`);
  run('peekFront(), peekBack()', () => [d.peekFront(), d.peekBack()]);
  run('popFront(), popBack()', () => [d.popFront(), d.popBack()]);
  run('get(1)', () => d.get(1));
  run('get(5)', () => d.get(5));
  run('popBack() on an empty deque', () => new Deque().popBack());
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
