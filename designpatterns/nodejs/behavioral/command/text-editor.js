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
   * Undoes the most recent command. If its `undo` throws, it stays on the undo stack.
   * @returns {boolean} false when there was nothing to undo
   */
  undo() {
    const command = this.#undoStack.at(-1);
    if (!command) {
      return false;
    }
    command.undo();
    this.#undoStack.pop();
    this.#redoStack.push(command);
    return true;
  }

  /**
   * Re-executes the most recently undone command. If its `execute` throws, it
   * stays on the redo stack.
   * @returns {boolean} false when there was nothing to redo
   */
  redo() {
    const command = this.#redoStack.at(-1);
    if (!command) {
      return false;
    }
    command.execute();
    this.#redoStack.pop();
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

/**
 * Runnable demo: runs append and delete commands through a
 * `CommandHistory`, undoes and redoes them, shows that a new command clears
 * the redo stack, that undo on an empty history is a no-op, that deleting
 * more than the text holds is undone exactly, and the error for a negative
 * delete count.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node behavioral/command/text-editor.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Command: text editor with undo / redo ==');
  const editor = new TextEditor();
  const history = new CommandHistory();
  const show = (step) =>
    console.log(`${step} -> "${editor.text}" (canUndo ${history.canUndo}, canRedo ${history.canRedo})`);
  history.execute(new AppendCommand(editor, 'Hello'));
  show("execute(append 'Hello')");
  history.execute(new AppendCommand(editor, ', world'));
  show("execute(append ', world')");
  history.execute(new DeleteCommand(editor, 7));
  show('execute(delete 7)');
  history.undo();
  show('undo()');
  history.undo();
  show('undo()');
  history.redo();
  show('redo()');
  history.undo();
  // A fresh command starts a new branch, so the undone ', world' cannot come back.
  history.execute(new AppendCommand(editor, '!'));
  show("undo(), execute(append '!')");
  console.log(`redo() -> ${history.redo()} (redo stack was cleared)`);
  // The delete command remembers what it removed, even past the start of the text.
  history.execute(new DeleteCommand(editor, 100));
  show('execute(delete 100)');
  history.undo();
  show('undo()');
  console.log(`new CommandHistory().undo() -> ${new CommandHistory().undo()}`);
  try {
    new DeleteCommand(editor, -1);
  } catch (err) {
    console.log(`new DeleteCommand(editor, -1) -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
