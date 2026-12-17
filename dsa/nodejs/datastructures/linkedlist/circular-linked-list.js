/**
 * Circular singly linked list: the last node points back to the first, so the
 * nodes form a ring.
 *
 * The list stores ONLY a `tail` pointer. Because the ring closes, `tail.next` is
 * the head, so both ends are one step away and `pushFront`, `pushBack` and
 * `popFront` are all O(1) with a single pointer. Rotating the list ("the head
 * moves forward k steps") is just moving `tail`: no node is relinked.
 *
 * Invariants:
 * - `tail === null` if and only if `size === 0`
 * - following `next` from `tail.next` visits exactly `size` nodes before
 *   returning to `tail.next`; a single node points to itself
 *
 * @module datastructures/linkedlist/circular-linked-list
 *
 * @author Animesh Kumar Dubey
 */
import { EmptyCollectionError } from '../errors.js';

/**
 * One node of the ring.
 * @template T
 */
class RingNode {
  /** @param {T} value */
  constructor(value) {
    /** @type {T} */
    this.value = value;
    /** @type {RingNode<T>} the ring is always closed, so `next` is never null */
    this.next = this;
  }
}

/**
 * Circular singly linked list with a tail pointer only.
 *
 * | operation                                       | time        |
 * |-------------------------------------------------|-------------|
 * | pushFront / pushBack / popFront / peeks / size  | O(1)        |
 * | rotate(k)                                       | O(k mod n)  |
 * | cycle(m)                                        | O(m)        |
 * | find / remove / toList                          | O(n)        |
 * | josephus(k)                                     | O(n * k)    |
 *
 * @template T
 */
export class CircularLinkedList {
  /** @type {RingNode<T>|null} */
  #tail = null;
  #size = 0;

  /**
   * Builds a list holding the given values in order (first value = head). O(n).
   * @template U
   * @param {Iterable<U>} values
   * @returns {CircularLinkedList<U>}
   */
  static from(values) {
    const list = new CircularLinkedList();
    for (const value of values) list.pushBack(value);
    return list;
  }

  /**
   * Adds `value` as the new head (between tail and the old head). O(1).
   * @param {T} value
   * @returns {void}
   */
  pushFront(value) {
    const node = new RingNode(value);
    if (this.#tail === null) {
      this.#tail = node; // a single node already points to itself
    } else {
      node.next = this.#tail.next;
      this.#tail.next = node;
    }
    this.#size += 1;
  }

  /**
   * Adds `value` as the new tail. O(1). Trick: insert it as the head, then
   * advance `tail` one step so the new node becomes the last one.
   * @param {T} value
   * @returns {void}
   */
  pushBack(value) {
    this.pushFront(value);
    this.#tail = /** @type {RingNode<T>} */ (this.#tail).next;
  }

  /**
   * Removes and returns the head. O(1).
   * @returns {T}
   * @throws {EmptyCollectionError} if the list is empty
   */
  popFront() {
    const tail = this.#requireTail('popFront');
    const head = tail.next;
    if (head === tail) {
      this.#tail = null; // removed the only node
    } else {
      tail.next = head.next;
    }
    this.#size -= 1;
    return head.value;
  }

  /**
   * Head value, not removed. O(1).
   * @returns {T}
   * @throws {EmptyCollectionError} if the list is empty
   */
  peekFront() {
    return this.#requireTail('peekFront').next.value;
  }

  /**
   * Tail value, not removed. O(1).
   * @returns {T}
   * @throws {EmptyCollectionError} if the list is empty
   */
  peekBack() {
    return this.#requireTail('peekBack').value;
  }

  /**
   * Moves the head forward `k` steps: `[1,2,3,4,5]` rotate 2 gives `[3,4,5,1,2]`.
   * Only `k mod size` steps are walked, so `rotate(13)` on 5 nodes costs 3 steps.
   * A no-op on an empty list. O(k mod n).
   * @param {number} k
   * @returns {void}
   * @throws {RangeError} if `k` is negative or not an integer (checked even when empty)
   */
  rotate(k) {
    if (!Number.isInteger(k) || k < 0) throw new RangeError(`rotate needs k >= 0, got ${k}`);
    if (this.#tail === null) return;
    for (let step = k % this.#size; step > 0; step -= 1) this.#tail = this.#tail.next;
  }

  /**
   * The first `count` values met walking `next` from the head, wrapping round
   * the ring: `[1,2,3]`, 7 gives `[1,2,3,1,2,3,1]`. Empty list gives `[]`. O(count).
   * @param {number} count
   * @returns {T[]}
   * @throws {RangeError} if `count` is negative or not an integer
   */
  cycle(count) {
    if (!Number.isInteger(count) || count < 0) throw new RangeError(`cycle needs n >= 0, got ${count}`);
    const out = [];
    if (this.#tail === null) return out;
    let node = this.#tail.next;
    for (let i = 0; i < count; i += 1) {
      out.push(node.value);
      node = node.next;
    }
    return out;
  }

  /**
   * Index (from the head) of the first node whose value is `=== value`. O(n).
   * @param {T} value
   * @returns {number} index, or -1 if absent
   */
  find(value) {
    if (this.#tail === null) return -1;
    let node = this.#tail.next;
    for (let index = 0; index < this.#size; index += 1) {
      if (node.value === value) return index;
      node = node.next;
    }
    return -1;
  }

  /**
   * Removes the first node (counting from the head) whose value is `=== value`. O(n).
   * @param {T} value
   * @returns {boolean} true if a node was removed
   */
  remove(value) {
    if (this.#tail === null) return false;
    // `previous` starts at the tail because the tail is the head's predecessor.
    let previous = this.#tail;
    for (let i = 0; i < this.#size; i += 1) {
      if (previous.next.value === value) {
        this.#removeAfter(previous);
        return true;
      }
      previous = previous.next;
    }
    return false;
  }

  /**
   * Josephus problem: counting starts at the head (which counts as 1), every
   * `k`-th node is removed, and counting restarts at the node after the removed
   * one. Values 1..7 with k = 3 give `[3, 6, 2, 7, 5, 1, 4]`. The list is EMPTY
   * afterwards. O(n * k).
   * @param {number} k
   * @returns {T[]} values in elimination order
   * @throws {RangeError} if `k < 1` or not an integer (checked even when empty)
   */
  josephus(k) {
    if (!Number.isInteger(k) || k < 1) throw new RangeError(`josephus needs k >= 1, got ${k}`);
    const order = [];
    // Keep a pointer to the node BEFORE the one being counted, so removal is O(1).
    // After a removal `previous.next` is the node after the removed one, which is
    // exactly where counting restarts.
    let previous = this.#tail;
    while (previous !== null && this.#size > 0) {
      for (let step = 1; step < k; step += 1) previous = previous.next;
      order.push(previous.next.value);
      this.#removeAfter(previous);
    }
    return order;
  }

  /**
   * Number of nodes. O(1).
   * @returns {number}
   */
  size() {
    return this.#size;
  }

  /**
   * Values once round the ring, starting at the head. O(n).
   * @returns {T[]}
   */
  toList() {
    return this.cycle(this.#size);
  }

  /**
   * Unlinks `previous.next`. If that node was the tail, its predecessor becomes
   * the new tail; if it was the only node, the list becomes empty. O(1).
   * @param {RingNode<T>} previous
   */
  #removeAfter(previous) {
    const doomed = previous.next;
    if (doomed === previous) {
      this.#tail = null; // the only node pointed to itself
    } else {
      previous.next = doomed.next;
      if (doomed === this.#tail) this.#tail = previous;
    }
    this.#size -= 1;
  }

  /**
   * @param {string} operation
   * @returns {RingNode<T>}
   */
  #requireTail(operation) {
    if (this.#tail === null) throw new EmptyCollectionError(`${operation} on an empty list`);
    return this.#tail;
  }
}
