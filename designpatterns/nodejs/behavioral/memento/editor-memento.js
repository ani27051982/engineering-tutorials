/**
 * Memento pattern: save and restore an editor's state without exposing it.
 *
 * - `Editor` is the originator: it creates snapshots of itself and is the
 *   only code that can read them back.
 * - `Snapshot` is the memento: a frozen object with no own properties.
 * - `History` is the caretaker: a bounded undo stack that never looks
 *   inside a snapshot.
 *
 * Opacity is real here: the state lives in a module-private `WeakMap` keyed
 * by the snapshot, so code outside this module (the caretaker included)
 * cannot read or change it. A `WeakMap` also lets a dropped snapshot be
 * garbage-collected together with its state.
 *
 * Behaviour matches `fixtures/regression/memento.json`.
 *
 * @module behavioral/memento/editor-memento
 *
 * @author Animesh Kumar Dubey
 */

/** @type {WeakMap<Snapshot, {owner: Editor, text: string, cursor: number}>} */
const STATES = new WeakMap();

/** Thrown by `History.pop()` when nothing was saved. */
export class EmptyHistoryError extends Error {
  constructor() {
    super('nothing to restore: the history is empty');
    this.name = 'EmptyHistoryError';
  }
}

/** An opaque, immutable token. Only `Editor.save()` creates useful ones. */
export class Snapshot {
  constructor() {
    Object.freeze(this);
  }

  /** @returns {string} says what it is without revealing the contents */
  toString() {
    return '[Snapshot]';
  }
}

/** The originator: a text buffer with a cursor. */
export class Editor {
  #text = '';
  #cursor = 0;

  /** @returns {string} the current text */
  text() {
    return this.#text;
  }

  /** @returns {number} cursor position (0 = before the first character) */
  cursor() {
    return this.#cursor;
  }

  /**
   * Inserts at the cursor and moves the cursor past the inserted text.
   * @param {string} s
   */
  type(s) {
    this.#text = this.#text.slice(0, this.#cursor) + s + this.#text.slice(this.#cursor);
    this.#cursor += s.length;
  }

  /**
   * @param {number} position 0..text length
   * @throws {RangeError} outside that range (nothing changes)
   */
  moveTo(position) {
    if (!Number.isInteger(position) || position < 0 || position > this.#text.length) {
      throw new RangeError(`position ${position} is outside 0..${this.#text.length}`);
    }
    this.#cursor = position;
  }

  /**
   * Deletes up to `count` characters before the cursor.
   * @param {number} count whole number >= 0
   * @throws {RangeError} for a negative count
   */
  backspace(count) {
    if (!Number.isInteger(count) || count < 0) throw new RangeError(`count must not be negative: ${count}`);
    const start = Math.max(0, this.#cursor - count);
    this.#text = this.#text.slice(0, start) + this.#text.slice(this.#cursor);
    this.#cursor = start;
  }

  /**
   * Captures text and cursor. Strings are immutable, so later edits cannot
   * reach the saved copy.
   * @returns {Snapshot}
   */
  save() {
    const snapshot = new Snapshot();
    STATES.set(snapshot, Object.freeze({ owner: this, text: this.#text, cursor: this.#cursor }));
    return snapshot;
  }

  /**
   * Puts text and cursor back exactly as they were.
   * @param {Snapshot} snapshot
   * @throws {RangeError} if the snapshot was not taken from this editor
   */
  restore(snapshot) {
    const state = STATES.get(snapshot);
    if (!state || state.owner !== this) throw new RangeError('snapshot belongs to a different editor');
    this.#text = state.text;
    this.#cursor = state.cursor;
  }
}

/**
 * The caretaker: a bounded undo stack. It only pushes and pops, so it works
 * for any kind of snapshot and cannot depend on what one holds.
 * @template S
 */
export class History {
  /** @type {S[]} */
  #stack = [];
  #maxSize;

  /**
   * @param {number} maxSize at least 1
   * @throws {RangeError} otherwise
   */
  constructor(maxSize) {
    if (!Number.isInteger(maxSize) || maxSize < 1) throw new RangeError(`maxSize must be >= 1: ${maxSize}`);
    this.#maxSize = maxSize;
  }

  /**
   * Stores a snapshot; when full, forgets the oldest (never the newest).
   * @param {S} snapshot
   */
  push(snapshot) {
    this.#stack.push(snapshot);
    if (this.#stack.length > this.#maxSize) this.#stack.shift();
  }

  /**
   * Removes and returns the newest snapshot.
   * @returns {S}
   * @throws {EmptyHistoryError} if nothing is saved
   */
  pop() {
    if (this.#stack.length === 0) throw new EmptyHistoryError();
    return /** @type {S} */ (this.#stack.pop());
  }

  /** @returns {number} stored snapshots */
  size() {
    return this.#stack.length;
  }

  /** @returns {boolean} whether nothing is stored */
  isEmpty() {
    return this.#stack.length === 0;
  }
}

/**
 * Runnable demo: the editor saves opaque snapshots into a caretaker
 * `History` before each edit, and undo restores them in reverse order (text
 * and cursor). Shows that the history drops its oldest snapshot when full,
 * that a snapshot reveals nothing, and the errors for undoing past the start
 * and restoring another editor's snapshot.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node behavioral/memento/editor-memento.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Memento: editor snapshots ==');
  const editor = new Editor();
  const history = new History(2);
  const show = (step) => console.log(`${step} -> "${editor.text()}" cursor ${editor.cursor()} (history ${history.size()})`);
  // Save *before* each edit, so popping returns the state to go back to.
  const edit = (step, change) => {
    history.push(editor.save());
    change();
    show(step);
  };
  edit("type('Hello')", () => editor.type('Hello'));
  edit("type(' world')", () => editor.type(' world'));
  edit("moveTo(5), type(',')", () => {
    editor.moveTo(5);
    editor.type(',');
  });
  // History(2) keeps only the two newest snapshots; the empty-editor one is gone.
  const snapshot = editor.save();
  console.log(`a snapshot looks like -> ${snapshot} (frozen ${Object.isFrozen(snapshot)}, keys [${Object.keys(snapshot)}])`);
  editor.restore(history.pop());
  show('undo');
  editor.restore(history.pop());
  show('undo');
  try {
    history.pop();
  } catch (err) {
    console.log(`undo with empty history -> error: ${err.name}: ${err.message}`);
  }
  try {
    new Editor().restore(snapshot);
  } catch (err) {
    console.log(`otherEditor.restore(snapshot) -> error: ${err.name}: ${err.message}`);
  }
  try {
    editor.moveTo(99);
  } catch (err) {
    console.log(`moveTo(99) -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
