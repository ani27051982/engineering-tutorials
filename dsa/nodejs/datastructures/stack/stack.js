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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link Stack}: push, peek and pop in LIFO order, a bracket-matching use case,
 * the empty stack and the error for popping it.
 *
 * Run from `dsa/nodejs`: `node datastructures/stack/stack.js`
 *
 * @returns {void}
 */
function main() {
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

  console.log('== Stack ==');
  const s = new Stack();
  for (const v of ['a', 'b', 'c']) s.push(v);
  console.log(`push "a", "b", "c" -> size ${s.size()}`);
  run('peek() (top, not removed)', () => s.peek());
  // Last in, first out.
  run('pop(), pop()', () => [s.pop(), s.pop()]);
  run('size() after two pops', () => s.size());

  // A classic use: brackets must close in the reverse order they opened.
  /** @param {string} text @returns {boolean} */
  const balanced = (text) => {
    const open = new Stack();
    /** @type {Record<string, string>} */
    const pairs = { ')': '(', ']': '[', '}': '{' };
    for (const ch of text) {
      if ('([{'.includes(ch)) open.push(ch);
      else if (ch in pairs && (open.isEmpty() || open.pop() !== pairs[ch])) return false;
    }
    return open.isEmpty();
  };
  run('balanced("{[()()]}")', () => balanced('{[()()]}'));
  run('balanced("([)]")', () => balanced('([)]'));

  s.pop();
  run('edge case: isEmpty() after popping everything', () => s.isEmpty());
  run('pop() on an empty stack', () => s.pop());
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
