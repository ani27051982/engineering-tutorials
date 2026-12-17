// Integration: the command lesson's CommandHistory drives the memento Editor.
// Each command saves a snapshot before it runs and restores it on undo, so no
// command needs its own inverse: the memento does that work.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { CommandHistory } from '../../behavioral/command/text-editor.js';
import { Editor } from '../../behavioral/memento/editor-memento.js';

/** A command whose undo restores the snapshot taken before execute. */
class SnapshotCommand {
  /**
   * @param {Editor} editor
   * @param {(e: Editor) => void} action
   */
  constructor(editor, action) {
    this.editor = editor;
    this.action = action;
    this.before = null;
  }

  execute() {
    const before = this.editor.save();
    this.action(this.editor); // throws before anything is recorded
    this.before = before;
  }

  undo() {
    this.editor.restore(this.before);
  }
}

const type = (e, s) => new SnapshotCommand(e, (ed) => ed.type(s));
const move = (e, p) => new SnapshotCommand(e, (ed) => ed.moveTo(p));
const backspace = (e, n) => new SnapshotCommand(e, (ed) => ed.backspace(n));

test('undo and redo through snapshots', () => {
  const editor = new Editor();
  const history = new CommandHistory();
  history.execute(type(editor, 'world'));
  history.execute(move(editor, 0));
  history.execute(type(editor, 'hello '));
  assert.equal(editor.text(), 'hello world');
  history.undo();
  assert.deepEqual([editor.text(), editor.cursor()], ['world', 0]);
  history.undo();
  assert.deepEqual([editor.text(), editor.cursor()], ['world', 5]);
  history.redo();
  history.redo();
  assert.deepEqual([editor.text(), editor.cursor()], ['hello world', 6]);
});

test('a failed command is not recorded and leaves the editor unchanged', () => {
  const editor = new Editor();
  const history = new CommandHistory();
  history.execute(type(editor, 'abc'));
  assert.throws(() => history.execute(move(editor, 99)), RangeError);
  assert.deepEqual([editor.text(), editor.cursor()], ['abc', 3]);
  history.undo();
  assert.equal(editor.text(), '');
  assert.equal(history.canUndo, false);
});

test('backspace past the start is undone exactly', () => {
  const editor = new Editor();
  const history = new CommandHistory();
  history.execute(type(editor, 'abc'));
  history.execute(backspace(editor, 10));
  assert.equal(editor.text(), '');
  history.undo();
  assert.deepEqual([editor.text(), editor.cursor()], ['abc', 3]);
});
