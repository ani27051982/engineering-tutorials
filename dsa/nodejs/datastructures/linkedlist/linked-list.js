/**
 * Singly linked list with both `head` and `tail` pointers.
 *
 * Keeping a tail pointer makes `pushBack` O(1). The price is one more invariant
 * to maintain: whenever the last node changes (pop, remove, reverse, emptying the
 * list) `tail` must be updated too. Forgetting this is the classic linked-list bug.
 *
 * Invariants:
 * - `head === null` if and only if `tail === null` if and only if `size === 0`
 * - `tail.next === null`
 * - following `next` from `head` visits exactly `size` nodes and ends at `tail`
 *
 * @module datastructures/linkedlist/linked-list
 *
 * @author Animesh Kumar Dubey
 */
import { EmptyCollectionError } from '../errors.js';

/**
 * One node of the list. Exported only so that the README can show its shape.
 * @template T
 */
export class ListNode {
  /**
   * @param {T} value
   * @param {ListNode<T>|null} [next]
   */
  constructor(value, next = null) {
    /** @type {T} */
    this.value = value;
    /** @type {ListNode<T>|null} */
    this.next = next;
  }
}

/**
 * Singly linked list.
 *
 * | operation              | time |
 * |------------------------|------|
 * | pushFront / pushBack   | O(1) |
 * | popFront / peekFront   | O(1) |
 * | popBack                | O(n) (must find the node before tail) |
 * | find / remove / reverse| O(n) |
 *
 * @template T
 */
export class LinkedList {
  /** @type {ListNode<T>|null} */
  #head = null;
  /** @type {ListNode<T>|null} */
  #tail = null;
  #size = 0;

  /**
   * Builds a list holding the given values in order.
   * @template U
   * @param {Iterable<U>} values
   * @returns {LinkedList<U>}
   */
  static from(values) {
    const list = new LinkedList();
    for (const value of values) list.pushBack(value);
    return list;
  }

  /**
   * Adds `value` before the current head. O(1).
   * @param {T} value
   * @returns {void}
   */
  pushFront(value) {
    this.#head = new ListNode(value, this.#head);
    if (this.#tail === null) this.#tail = this.#head; // list was empty
    this.#size += 1;
  }

  /**
   * Adds `value` after the current tail. O(1) thanks to the tail pointer.
   * @param {T} value
   * @returns {void}
   */
  pushBack(value) {
    const node = new ListNode(value);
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
    const head = this.#requireHead('popFront');
    this.#head = head.next;
    if (this.#head === null) this.#tail = null; // removed the only node
    this.#size -= 1;
    return head.value;
  }

  /**
   * Removes and returns the last value. O(n): a singly linked node does not know
   * its predecessor, so we walk from the head to the node before the tail.
   * @returns {T}
   * @throws {EmptyCollectionError} if the list is empty
   */
  popBack() {
    const head = this.#requireHead('popBack');
    const tail = /** @type {ListNode<T>} */ (this.#tail);
    if (head === tail) {
      this.#head = null;
      this.#tail = null;
    } else {
      let before = head;
      while (before.next !== tail) before = /** @type {ListNode<T>} */ (before.next);
      before.next = null;
      this.#tail = before;
    }
    this.#size -= 1;
    return tail.value;
  }

  /**
   * Returns the first value without removing it. O(1).
   * @returns {T}
   * @throws {EmptyCollectionError} if the list is empty
   */
  peekFront() {
    return this.#requireHead('peekFront').value;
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
   * Unlinks the first node whose value is `=== value`. O(n).
   * @param {T} value
   * @returns {boolean} true if a node was removed
   */
  remove(value) {
    // `previous` trails one node behind so we can splice `current` out.
    let previous = null;
    let current = this.#head;
    while (current !== null && current.value !== value) {
      previous = current;
      current = current.next;
    }
    if (current === null) return false;

    if (previous === null) {
      this.#head = current.next;
    } else {
      previous.next = current.next;
    }
    if (current === this.#tail) this.#tail = previous; // removed the last node
    this.#size -= 1;
    return true;
  }

  /**
   * Reverses the list in place by flipping every `next` pointer. O(n) time, O(1) space.
   * @returns {void}
   */
  reverse() {
    let previous = null;
    let current = this.#head;
    this.#tail = this.#head; // the old head becomes the new tail
    while (current !== null) {
      const next = current.next; // remember the rest before we cut the link
      current.next = previous;
      previous = current;
      current = next;
    }
    this.#head = previous;
  }

  /**
   * Number of nodes. O(1) because we keep a counter.
   * @returns {number}
   */
  size() {
    return this.#size;
  }

  /**
   * Values from head to tail as a plain array. O(n).
   * @returns {T[]}
   */
  toList() {
    return [...this];
  }

  /**
   * Iterates from head to tail.
   * @returns {Iterator<T>}
   */
  *[Symbol.iterator]() {
    for (let node = this.#head; node !== null; node = node.next) yield node.value;
  }

  /**
   * @param {string} operation name used in the error message
   * @returns {ListNode<T>}
   */
  #requireHead(operation) {
    if (this.#head === null) throw new EmptyCollectionError(`${operation} on an empty list`);
    return this.#head;
  }
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link LinkedList} and the two variants in this folder: `DoublyLinkedList`
 * (O(1) at both ends, walks backwards) and `CircularLinkedList` (rotate, cycle, Josephus), with
 * the errors on empty lists.
 *
 * Run from `dsa/nodejs`: `node datastructures/linkedlist/linked-list.js`
 *
 * @returns {Promise<void>}
 */
async function main() {
  // Loaded lazily so importing linked-list.js never loads the other two lessons.
  const { DoublyLinkedList } = await import('./doubly-linked-list.js');
  const { CircularLinkedList } = await import('./circular-linked-list.js');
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

  console.log('== Singly linked list ==');
  const list = LinkedList.from([2, 3]);
  list.pushFront(1);
  list.pushBack(4);
  console.log(`from [2, 3], pushFront 1, pushBack 4 -> ${show(list.toList())}`);
  run('find(3) (index)', () => list.find(3));
  run('remove(3)', () => list.remove(3));
  // reverse() flips every next pointer in place: no new nodes.
  list.reverse();
  console.log(`reverse() -> ${show(list.toList())}`);
  // popBack is O(n) here: the node before the tail can only be found by walking from the head.
  run('popFront(), popBack()', () => [list.popFront(), list.popBack()]);
  run('edge case: remove(42) (absent)', () => list.remove(42));
  run('popFront() on an empty list', () => new LinkedList().popFront());

  console.log('== Doubly linked list ==');
  const dll = DoublyLinkedList.from(['a', 'b', 'd']);
  dll.insert(2, 'c');
  console.log(`from ["a", "b", "d"], insert(2, "c") -> ${show(dll.toList())}`);
  // prev pointers make the backward walk and popBack O(1).
  console.log(`toListReverse() -> ${show(dll.toListReverse())}`);
  run('popBack(), removeAt(0)', () => [dll.popBack(), dll.removeAt(0)]);
  run('get(5)', () => dll.get(5));

  console.log('== Circular linked list ==');
  const ring = CircularLinkedList.from([1, 2, 3, 4, 5]);
  ring.rotate(2);
  console.log(`from [1..5], rotate(2) -> ${show(ring.toList())}`);
  run('cycle(8) (wraps round the ring)', () => ring.cycle(8));
  // Josephus: every k-th person leaves the circle; the list is empty afterwards.
  run('josephus(3) on 1..7', () => CircularLinkedList.from([1, 2, 3, 4, 5, 6, 7]).josephus(3));
  run('rotate(-1)', () => ring.rotate(-1));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
