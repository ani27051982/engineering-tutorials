/**
 * Array-backed binary heap: a complete binary tree stored level by level in an
 * array, with no pointers. For the node at index `i`:
 * - children at `2i + 1` and `2i + 2`
 * - parent at `floor((i - 1) / 2)`
 *
 * Heap property (the invariant): no child comes BEFORE its parent in the
 * heap's order. For a min-heap every parent is <= its children, so the
 * smallest value is always at index 0.
 *
 * - `push` appends at the end (keeps the tree complete) and SIFTS UP: swap with
 *   the parent while the new value should come first.
 * - `pop` takes the root, moves the LAST element to the root and SIFTS DOWN:
 *   swap with the child that should come first (the smaller child in a
 *   min-heap; picking the other child would put a larger value above a smaller
 *   one) until neither child should come first.
 * - `heapify` builds a heap from an arbitrary list bottom-up: sift down every
 *   internal node from index `n/2 - 1` down to 0. That costs O(n) in total, not
 *   O(n log n), because most nodes are near the bottom and sift only a little.
 *
 * @module datastructures/heap/binary-heap
 *
 * @author Animesh Kumar Dubey
 */
import { EmptyCollectionError } from '../errors.js';

/**
 * Generic binary heap ordered by a comparator: `compare(a, b) < 0` means `a`
 * must come out before `b`. {@link BinaryMinHeap} and {@link BinaryMaxHeap}
 * fix the comparator; the priority queue lesson reuses this class directly.
 *
 * | operation       | time      |
 * |-----------------|-----------|
 * | push / pop      | O(log n)  |
 * | peek / size     | O(1)      |
 * | heapify         | O(n)      |
 * | drain           | O(n log n)|
 *
 * @template T
 */
export class BinaryHeap {
  /** @type {T[]} */
  #items = [];
  /** @type {(a: T, b: T) => number} */
  #compare;

  /**
   * @param {(a: T, b: T) => number} compare negative when `a` must come out first
   */
  constructor(compare) {
    if (typeof compare !== 'function') throw new TypeError('BinaryHeap needs a comparator function');
    this.#compare = compare;
  }

  /**
   * Adds `value`, then sifts it up. O(log n).
   * @param {T} value
   * @returns {void}
   */
  push(value) {
    this.#items.push(value);
    this.#siftUp(this.#items.length - 1);
  }

  /**
   * Removes and returns the first value in heap order. O(log n).
   * @returns {T}
   * @throws {EmptyCollectionError} if the heap is empty
   */
  pop() {
    this.#requireNotEmpty('pop');
    const items = this.#items;
    const top = items[0];
    const last = /** @type {T} */ (items.pop());
    // If the root WAS the last element there is nothing left to sift; writing
    // `last` back to index 0 would resurrect the value we just removed.
    if (items.length > 0) {
      items[0] = last;
      this.#siftDown(0);
    }
    return top;
  }

  /**
   * First value in heap order, not removed. O(1).
   * @returns {T}
   * @throws {EmptyCollectionError} if the heap is empty
   */
  peek() {
    this.#requireNotEmpty('peek');
    return this.#items[0];
  }

  /**
   * REPLACES the contents with `values`, building the heap bottom-up in O(n).
   * The input array is copied, never modified.
   * @param {Iterable<T>} values
   * @returns {void}
   */
  heapify(values) {
    this.#items = [...values];
    for (let i = (this.#items.length >> 1) - 1; i >= 0; i -= 1) this.#siftDown(i);
  }

  /**
   * Pops everything, returning the values in pop order; the heap is empty
   * afterwards (an empty heap gives `[]`). O(n log n).
   * @returns {T[]}
   */
  drain() {
    const out = [];
    while (this.#items.length > 0) out.push(this.pop());
    return out;
  }

  /**
   * Number of stored values. O(1).
   * @returns {number}
   */
  size() {
    return this.#items.length;
  }

  /**
   * True when the heap holds nothing. O(1).
   * @returns {boolean}
   */
  isEmpty() {
    return this.#items.length === 0;
  }

  /** @param {number} index */
  #siftUp(index) {
    const items = this.#items;
    let child = index;
    while (child > 0) {
      const parent = (child - 1) >> 1;
      if (this.#compare(items[child], items[parent]) >= 0) break; // parent already first
      [items[child], items[parent]] = [items[parent], items[child]];
      child = parent;
    }
  }

  /** @param {number} index */
  #siftDown(index) {
    const items = this.#items;
    const n = items.length;
    let parent = index;
    for (;;) {
      const left = 2 * parent + 1;
      const right = left + 1;
      // Pick the child that must come out FIRST (the smaller one in a min-heap).
      let first = parent;
      if (left < n && this.#compare(items[left], items[first]) < 0) first = left;
      if (right < n && this.#compare(items[right], items[first]) < 0) first = right;
      if (first === parent) return;
      [items[parent], items[first]] = [items[first], items[parent]];
      parent = first;
    }
  }

  /** @param {string} operation */
  #requireNotEmpty(operation) {
    if (this.#items.length === 0) throw new EmptyCollectionError(`${operation} on an empty heap`);
  }
}

/**
 * Binary MIN-heap of numbers: `pop()` returns the smallest value.
 * Same complexity as {@link BinaryHeap}.
 */
export class BinaryMinHeap extends BinaryHeap {
  /** Creates an empty min-heap ordered by `a - b`. */
  constructor() {
    super((a, b) => a - b);
  }
}

/**
 * Binary MAX-heap of numbers: `pop()` returns the largest value.
 * Same complexity as {@link BinaryHeap}.
 */
export class BinaryMaxHeap extends BinaryHeap {
  /** Creates an empty max-heap ordered by `b - a`. */
  constructor() {
    super((a, b) => b - a);
  }
}
