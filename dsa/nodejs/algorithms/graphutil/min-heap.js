/**
 * Binary min-heap of `[priority, value]` pairs: the priority queue used by
 * Dijkstra (and later by other graph lessons such as Prim or A*).
 * Support code, not a lesson: the heap lesson itself lives in
 * `datastructures/heap/`.
 *
 * JavaScript has no heap in its standard library, so we write the textbook one.
 * Stored as an array where the children of index `i` are `2i+1` and `2i+2`.
 * Heap property (invariant): every parent's priority <= its children's priorities,
 * so the minimum is always at index 0.
 *
 * @module algorithms/graphutil/min-heap
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Min-priority queue.
 *
 * | operation | time     |
 * |-----------|----------|
 * | push      | O(log n) |
 * | pop       | O(log n) |
 * | peek/size | O(1)     |
 *
 * @template T
 */
export class MinHeap {
  /** @type {Array<[number, T]>} */
  #items = [];

  /**
   * Adds `value` with the given `priority` (smaller = served first).
   * @param {number} priority
   * @param {T} value
   * @returns {void}
   */
  push(priority, value) {
    this.#items.push([priority, value]);
    // Sift up: swap with the parent while we are smaller than it.
    let i = this.#items.length - 1;
    while (i > 0) {
      const parent = (i - 1) >> 1;
      if (this.#items[parent][0] <= this.#items[i][0]) break;
      this.#swap(i, parent);
      i = parent;
    }
  }

  /**
   * Removes and returns the pair with the smallest priority.
   * @returns {[number, T] | undefined} undefined when empty (callers check size first)
   */
  pop() {
    const items = this.#items;
    if (items.length === 0) return undefined;
    const top = items[0];
    const last = /** @type {[number, T]} */ (items.pop());
    if (items.length > 0) {
      // Move the last leaf to the root, then sift it down.
      items[0] = last;
      let i = 0;
      for (;;) {
        const left = 2 * i + 1;
        const right = left + 1;
        let smallest = i;
        if (left < items.length && items[left][0] < items[smallest][0]) smallest = left;
        if (right < items.length && items[right][0] < items[smallest][0]) smallest = right;
        if (smallest === i) break;
        this.#swap(i, smallest);
        i = smallest;
      }
    }
    return top;
  }

  /**
   * Smallest pair without removing it.
   * @returns {[number, T] | undefined}
   */
  peek() {
    return this.#items[0];
  }

  /**
   * Number of stored pairs.
   * @returns {number}
   */
  size() {
    return this.#items.length;
  }

  /**
   * @param {number} i
   * @param {number} j
   */
  #swap(i, j) {
    [this.#items[i], this.#items[j]] = [this.#items[j], this.#items[i]];
  }
}
