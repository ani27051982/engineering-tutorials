/**
 * Command pattern: every edit is an object with `execute()` and `undo()`,
 * so a history can undo and redo edits without knowing what they do.
 *
 * - {@link TextEditor} is the *receiver* (it owns the text).
 * - {@link AppendCommand} and {@link DeleteCommand} are *commands*.
 * - {@link CommandHistory} is the *invoker*: it runs commands and keeps the
 *   undo and redo stacks. It works with any object that has `execute` and
 *   `undo`, which the integration tests use to drive the order state machine.
 *
 * Rules (matching `fixtures/regression/command.json`):
 * - executing a new command clears the redo stack;
 * - undo or redo with an empty stack is a no-op.
 *
 * @module behavioral/command/text-editor
 *
 * @author Animesh Kumar Dubey
 */

/**
 * The command interface.
 * @typedef {object} Command
 * @property {() => void} execute perform the action
 * @property {() => void} undo revert exactly what `execute` did
 */

/** The receiver: a plain text buffer. */
export class TextEditor {
  /** @param {string} [text] initial text */
  constructor(text = '') {
    this.text = text;
  }

  /** @param {string} s text to add at the end */
  append(s) {
    this.text += s;
  }

  /**
   * Removes up to `n` characters from the end.
   * @param {number} n
   * @returns {string} the characters actually removed (may be fewer than n)
   */
  deleteLast(n) {
    const keep = Math.max(0, this.text.length - n);
    const removed = this.text.slice(keep);
    this.text = this.text.slice(0, keep);
    return removed;
  }
}

/** Appends text; undo removes exactly that text. */
export class AppendCommand {
  /**
   * @param {TextEditor} editor
   * @param {string} text
   */
  constructor(editor, text) {
    this.editor = editor;
    this.text = String(text);
  }

  /** Appends the text. */
  execute() {
    this.editor.append(this.text);
  }

  /** Removes the appended text. */
  undo() {
    this.editor.deleteLast(this.text.length);
  }
}

/** Deletes the last `count` characters; undo puts back what was really removed. */
export class DeleteCommand {
  /**
   * @param {TextEditor} editor
   * @param {number} count non-negative integer; larger than the text clears it
   */
  constructor(editor, count) {
    if (!Number.isInteger(count) || count < 0) {
      throw new RangeError(`delete count must be a non-negative integer, got ${count}`);
    }
    this.editor = editor;
    this.count = count;
    /** Text removed by the last execute; needed because count may exceed the text length. */
    this.removed = '';
  }

  /** Deletes and remembers the removed text. */
  execute() {
    this.removed = this.editor.deleteLast(this.count);
  }

  /** Restores the removed text. */
  undo() {
    this.editor.append(this.removed);
  }
}

/** The invoker: runs commands and manages undo/redo. */
export class CommandHistory {
  /** @type {Command[]} */
  #undoStack = [];
  /** @type {Command[]} */
  #redoStack = [];

  /**
   * Executes a command and records it. If `execute` throws, nothing is
   * recorded and the redo stack is kept.
   * @param {Command} command
   */
  execute(command) {
    command.execute();
    this.#undoStack.push(command);
    // A new action starts a new branch of history: the old "future" is gone.
    this.#redoStack.length = 0;
  }

  /**
   * Undoes the most recent command.
   * @returns {boolean} false when there was nothing to undo
   */
  undo() {
    const command = this.#undoStack.pop();
    if (!command) {
      return false;
    }
    command.undo();
    this.#redoStack.push(command);
    return true;
  }

  /**
   * Re-executes the most recently undone command.
   * @returns {boolean} false when there was nothing to redo
   */
  redo() {
    const command = this.#redoStack.pop();
    if (!command) {
      return false;
    }
    command.execute();
    this.#undoStack.push(command);
    return true;
  }

  /** @returns {boolean} */
  get canUndo() {
    return this.#undoStack.length > 0;
  }

  /** @returns {boolean} */
  get canRedo() {
    return this.#redoStack.length > 0;
  }
}
