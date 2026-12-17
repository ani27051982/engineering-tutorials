/**
 * Doubly linked list: every node knows both its successor (`next`) and its
 * predecessor (`prev`), and the list keeps both `head` and `tail`.
 *
 * The extra back pointer buys O(1) work at BOTH ends (a singly linked list needs
 * O(n) for `popBack`) and lets an index walk start from whichever end is nearer.
 * The price: every splice must fix four pointers instead of two, and forgetting
 * one of them leaves a list that looks right walking forwards but wrong walking
 * backwards. That is why `toListReverse()` exists: it walks the `prev` links
 * only, so the tests see both directions.
 *
 * Invariants:
 * - `head === null` if and only if `tail === null` if and only if `size === 0`
 * - `head.prev === null` and `tail.next === null`
 * - for every node `n` with a successor, `n.next.prev === n`
 *
 * @module datastructures/linkedlist/doubly-linked-list
 *
 * @author Animesh Kumar Dubey
 */
import { EmptyCollectionError } from '../errors.js';

/**
 * One node of a doubly linked list.
 * @template T
 */
class DoublyNode {
  /** @param {T} value */
  constructor(value) {
    /** @type {T} */
    this.value = value;
    /** @type {DoublyNode<T>|null} */
    this.prev = null;
    /** @type {DoublyNode<T>|null} */
    this.next = null;
  }
}

/**
 * Doubly linked list with head and tail pointers.
 *
 * | operation                                   | time            |
 * |---------------------------------------------|-----------------|
 * | pushFront / pushBack / popFront / popBack   | O(1)            |
 * | peekFront / peekBack / size                 | O(1)            |
 * | get / insert / removeAt                     | O(min(i, n - i))|
 * | find / remove / reverse / toList            | O(n)            |
 *
 * @template T
 */
export class DoublyLinkedList {
  /** @type {DoublyNode<T>|null} */
  #head = null;
  /** @type {DoublyNode<T>|null} */
  #tail = null;
  #size = 0;

  /**
   * Builds a list holding the given values in order. O(n).
   * @template U
   * @param {Iterable<U>} values
   * @returns {DoublyLinkedList<U>}
   */
  static from(values) {
    const list = new DoublyLinkedList();
    for (const value of values) list.pushBack(value);
    return list;
  }

  /**
   * Adds `value` before the head. O(1).
   * @param {T} value
   * @returns {void}
   */
  pushFront(value) {
    const node = new DoublyNode(value);
    node.next = this.#head;
    if (this.#head === null) {
      this.#tail = node; // empty list: the node is both ends
    } else {
      this.#head.prev = node;
    }
    this.#head = node;
    this.#size += 1;
  }

  /**
   * Adds `value` after the tail. O(1).
   * @param {T} value
   * @returns {void}
   */
  pushBack(value) {
    const node = new DoublyNode(value);
    node.prev = this.#tail;
    if (this.#tail === null) {
      this.#head = node;
    } else {
      this.#tail.next = node;
    }
    this.#tail = node;
    this.#size += 1;
  }

  /**
   * Removes and returns the first value. O(1).
   * @returns {T}
   * @throws {EmptyCollectionError} if the list is empty
   */
  popFront() {
    const head = this.#requireNode(this.#head, 'popFront');
    this.#unlink(head);
    return head.value;
  }

  /**
   * Removes and returns the last value. O(1): the tail knows its predecessor.
   * @returns {T}
   * @throws {EmptyCollectionError} if the list is empty
   */
  popBack() {
    const tail = this.#requireNode(this.#tail, 'popBack');
    this.#unlink(tail);
    return tail.value;
  }

  /**
   * First value, not removed. O(1).
   * @returns {T}
   * @throws {EmptyCollectionError} if the list is empty
   */
  peekFront() {
    return this.#requireNode(this.#head, 'peekFront').value;
  }

  /**
   * Last value, not removed. O(1).
   * @returns {T}
   * @throws {EmptyCollectionError} if the list is empty
   */
  peekBack() {
    return this.#requireNode(this.#tail, 'peekBack').value;
  }

  /**
   * Value at position `index` (0 = head). O(min(i, n - i)).
   * @param {number} index
   * @returns {T}
   * @throws {RangeError} unless `0 <= index < size`
   */
  get(index) {
    this.#checkIndex(index, this.#size);
    return this.#nodeAt(index).value;
  }

  /**
   * Inserts `value` so that afterwards `get(index) === value`; `index === size`
   * appends. O(min(i, n - i)).
   * @param {number} index
   * @param {T} value
   * @returns {void}
   * @throws {RangeError} unless `0 <= index <= size`
   */
  insert(index, value) {
    this.#checkIndex(index, this.#size + 1);
    if (index === 0) {
      this.pushFront(value);
      return;
    }
    if (index === this.#size) {
      this.pushBack(value);
      return;
    }
    // Middle: splice between `before` and `after`. All FOUR links change;
    // forgetting `after.prev = node` breaks only the backward walk.
    const after = this.#nodeAt(index);
    const before = /** @type {DoublyNode<T>} */ (after.prev);
    const node = new DoublyNode(value);
    node.prev = before;
    node.next = after;
    before.next = node;
    after.prev = node;
    this.#size += 1;
  }

  /**
   * Removes and returns the value at `index`. O(min(i, n - i)).
   * @param {number} index
   * @returns {T}
   * @throws {RangeError} unless `0 <= index < size`
   */
  removeAt(index) {
    this.#checkIndex(index, this.#size);
    const node = this.#nodeAt(index);
    this.#unlink(node);
    return node.value;
  }

  /**
   * Index of the first node whose value is `=== value`. O(n).
   * @param {T} value
   * @returns {number} index, or -1 if absent
   */
  find(value) {
    let index = 0;
    for (let node = this.#head; node !== null; node = node.next) {
      if (node.value === value) return index;
      index += 1;
    }
    return -1;
  }

  /**
   * Removes the FIRST node whose value is `=== value`. O(n).
   * @param {T} value
   * @returns {boolean} true if a node was removed
   */
  remove(value) {
    for (let node = this.#head; node !== null; node = node.next) {
      if (node.value === value) {
        this.#unlink(node);
        return true;
      }
    }
    return false;
  }

  /**
   * Reverses the list in place: swap `prev`/`next` of every node, then swap
   * head and tail. O(n) time, O(1) extra space.
   * @returns {void}
   */
  reverse() {
    let node = this.#head;
    while (node !== null) {
      const next = node.next; // save before swapping
      node.next = node.prev;
      node.prev = next;
      node = next;
    }
    [this.#head, this.#tail] = [this.#tail, this.#head];
  }

  /**
   * Number of nodes. O(1).
   * @returns {number}
   */
  size() {
    return this.#size;
  }

  /**
   * Values from head to tail, following `next`. O(n).
   * @returns {T[]}
   */
  toList() {
    const out = [];
    for (let node = this.#head; node !== null; node = node.next) out.push(node.value);
    return out;
  }

  /**
   * Values from tail to head, following ONLY the `prev` links. O(n).
   * A missing back link shows up here even when `toList()` looks right.
   * @returns {T[]}
   */
  toListReverse() {
    const out = [];
    for (let node = this.#tail; node !== null; node = node.prev) out.push(node.value);
    return out;
  }

  /**
   * Iterates from head to tail.
   * @returns {Iterator<T>}
   */
  *[Symbol.iterator]() {
    for (let node = this.#head; node !== null; node = node.next) yield node.value;
  }

  /**
   * Detaches `node` from the list, fixing both neighbours and both ends. O(1).
   * Popping the only node clears head AND tail (both neighbours are null).
   * @param {DoublyNode<T>} node
   */
  #unlink(node) {
    if (node.prev === null) {
      this.#head = node.next;
    } else {
      node.prev.next = node.next;
    }
    if (node.next === null) {
      this.#tail = node.prev;
    } else {
      node.next.prev = node.prev;
    }
    node.prev = null;
    node.next = null;
    this.#size -= 1;
  }

  /**
   * Node at a valid index, walking from the nearer end. O(min(i, n - i)).
   * @param {number} index
   * @returns {DoublyNode<T>}
   */
  #nodeAt(index) {
    if (index < this.#size / 2) {
      let node = /** @type {DoublyNode<T>} */ (this.#head);
      for (let i = 0; i < index; i += 1) node = /** @type {DoublyNode<T>} */ (node.next);
      return node;
    }
    let node = /** @type {DoublyNode<T>} */ (this.#tail);
    for (let i = this.#size - 1; i > index; i -= 1) node = /** @type {DoublyNode<T>} */ (node.prev);
    return node;
  }

  /**
   * @param {number} index
   * @param {number} limit exclusive upper bound
   */
  #checkIndex(index, limit) {
    if (!Number.isInteger(index) || index < 0 || index >= limit) {
      throw new RangeError(`index ${index} out of range [0, ${limit})`);
    }
  }

  /**
   * @param {DoublyNode<T>|null} node
   * @param {string} operation
   * @returns {DoublyNode<T>}
   */
  #requireNode(node, operation) {
    if (node === null) throw new EmptyCollectionError(`${operation} on an empty list`);
    return node;
  }
}
