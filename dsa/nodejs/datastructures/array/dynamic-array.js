/**
 * A growable array built on top of a fixed-size backing store.
 *
 * JavaScript arrays already grow by themselves, so to show what really happens
 * inside `ArrayList` / `Vec` / `std::vector` we pre-allocate a backing array of
 * `capacity` slots and only ever write into slots `0 .. size-1`.
 *
 * Invariants (true after every public method returns):
 * - `0 <= size <= capacity`
 * - slots `0 .. size-1` hold the elements in order; slots `size .. capacity-1` are unused
 * - capacity starts at {@link INITIAL_CAPACITY}, doubles when full and never shrinks
 *
 * @module datastructures/array/dynamic-array
 *
 * @author Animesh Kumar Dubey
 */

/** Capacity of a brand-new array. */
export const INITIAL_CAPACITY = 4;

/**
 * Dynamic (growable) array of arbitrary values.
 *
 * | operation          | time            |
 * |--------------------|-----------------|
 * | push               | O(1) amortized  |
 * | get / set          | O(1)            |
 * | insert / remove    | O(n)            |
 * | indexOf            | O(n)            |
 *
 * @template T
 */
export class DynamicArray {
  /** @type {Array<T|undefined>} fixed-length backing store */
  #data;
  /** @type {number} number of slots in use */
  #size = 0;

  /** Creates an empty array with capacity {@link INITIAL_CAPACITY}. */
  constructor() {
    this.#data = new Array(INITIAL_CAPACITY);
  }

  /**
   * Builds a dynamic array holding the given values in order.
   * @template U
   * @param {Iterable<U>} values
   * @returns {DynamicArray<U>}
   */
  static from(values) {
    const array = new DynamicArray();
    for (const value of values) array.push(value);
    return array;
  }

  /**
   * Appends `value` at the end. O(1) amortized: a resize copies n elements,
   * but doubling means it happens only after n cheap pushes.
   * @param {T} value
   * @returns {void}
   */
  push(value) {
    this.#ensureRoomForOneMore();
    this.#data[this.#size] = value;
    this.#size += 1;
  }

  /**
   * Returns the element at `index`. O(1).
   * @param {number} index 0-based position
   * @returns {T}
   * @throws {RangeError} if `index` is not in `0 .. size-1`
   */
  get(index) {
    this.#checkIndex(index, this.#size - 1);
    return /** @type {T} */ (this.#data[index]);
  }

  /**
   * Replaces the element at `index`. O(1).
   * @param {number} index 0-based position
   * @param {T} value
   * @returns {void}
   * @throws {RangeError} if `index` is not in `0 .. size-1`
   */
  set(index, value) {
    this.#checkIndex(index, this.#size - 1);
    this.#data[index] = value;
  }

  /**
   * Inserts `value` at `index`, shifting later elements one slot right. O(n).
   * `index === size` is allowed and behaves like {@link push}.
   * @param {number} index 0-based position in `0 .. size`
   * @param {T} value
   * @returns {void}
   * @throws {RangeError} if `index` is not in `0 .. size`
   */
  insert(index, value) {
    this.#checkIndex(index, this.#size);
    this.#ensureRoomForOneMore();
    // Walk right-to-left so no element is overwritten before it is moved.
    for (let i = this.#size; i > index; i -= 1) {
      this.#data[i] = this.#data[i - 1];
    }
    this.#data[index] = value;
    this.#size += 1;
  }

  /**
   * Removes and returns the element at `index`, shifting later elements left. O(n).
   * @param {number} index 0-based position
   * @returns {T} the removed element
   * @throws {RangeError} if `index` is not in `0 .. size-1`
   */
  remove(index) {
    this.#checkIndex(index, this.#size - 1);
    const removed = /** @type {T} */ (this.#data[index]);
    for (let i = index; i < this.#size - 1; i += 1) {
      this.#data[i] = this.#data[i + 1];
    }
    this.#size -= 1;
    // Clear the vacated slot so the garbage collector can reclaim the value.
    this.#data[this.#size] = undefined;
    return removed;
  }

  /**
   * Position of the first element strictly equal (`===`) to `value`. O(n).
   * @param {T} value
   * @returns {number} index, or -1 when absent
   */
  indexOf(value) {
    for (let i = 0; i < this.#size; i += 1) {
      if (this.#data[i] === value) return i;
    }
    return -1;
  }

  /**
   * Number of stored elements. O(1).
   * @returns {number}
   */
  size() {
    return this.#size;
  }

  /**
   * Number of slots in the backing store. O(1).
   * @returns {number}
   */
  capacity() {
    return this.#data.length;
  }

  /**
   * Copies the elements into a plain JavaScript array. O(n).
   * @returns {T[]}
   */
  toList() {
    return /** @type {T[]} */ (this.#data.slice(0, this.#size));
  }

  /**
   * Iterates over the elements in order, so `for...of` and spread work.
   * @returns {Iterator<T>}
   */
  *[Symbol.iterator]() {
    for (let i = 0; i < this.#size; i += 1) yield /** @type {T} */ (this.#data[i]);
  }

  /** Doubles the backing store when every slot is used. */
  #ensureRoomForOneMore() {
    if (this.#size < this.#data.length) return;
    const bigger = new Array(this.#data.length * 2);
    for (let i = 0; i < this.#size; i += 1) bigger[i] = this.#data[i];
    this.#data = bigger;
  }

  /**
   * @param {number} index
   * @param {number} maxInclusive largest legal index
   */
  #checkIndex(index, maxInclusive) {
    if (!Number.isInteger(index) || index < 0 || index > maxInclusive) {
      throw new RangeError(`index ${index} out of range 0..${maxInclusive}`);
    }
  }
}
