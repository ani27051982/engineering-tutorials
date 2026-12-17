/**
 * Last-in, first-out stack.
 *
 * Backed by a JavaScript array used only through `push`/`pop` at its end, both
 * of which are amortized O(1). Using `shift`/`unshift` at the front would make
 * every operation O(n), which is the most common mistake when hand-rolling a stack.
 *
 * @module datastructures/stack/stack
 *
 * @author Animesh Kumar Dubey
 */
import { EmptyCollectionError } from '../errors.js';

/**
 * LIFO stack. All operations are O(1) (push is amortized O(1)).
 * @template T
 */
export class Stack {
  /** @type {T[]} the top of the stack is the LAST element */
  #items = [];

  /**
   * Puts `value` on top.
   * @param {T} value
   * @returns {void}
   */
  push(value) {
    this.#items.push(value);
  }

  /**
   * Removes and returns the top value.
   * @returns {T}
   * @throws {EmptyCollectionError} if the stack is empty
   */
  pop() {
    this.#requireNotEmpty('pop');
    return /** @type {T} */ (this.#items.pop());
  }

  /**
   * Returns the top value without removing it.
   * @returns {T}
   * @throws {EmptyCollectionError} if the stack is empty
   */
  peek() {
    this.#requireNotEmpty('peek');
    return this.#items[this.#items.length - 1];
  }

  /**
   * Number of stored values.
   * @returns {number}
   */
  size() {
    return this.#items.length;
  }

  /**
   * True when the stack holds nothing.
   * @returns {boolean}
   */
  isEmpty() {
    return this.#items.length === 0;
  }

  /** @param {string} operation */
  #requireNotEmpty(operation) {
    // Explicit check: Array#pop on [] returns undefined silently, which would
    // hide bugs and make "stored undefined" indistinguishable from "empty".
    if (this.#items.length === 0) throw new EmptyCollectionError(`${operation} on an empty stack`);
  }
}
