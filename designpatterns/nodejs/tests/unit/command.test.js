// Unit tests: behavioral/command
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { TextEditor, AppendCommand, DeleteCommand, CommandHistory } from '../../behavioral/command/text-editor.js';

function setup() {
  const editor = new TextEditor();
  return { editor, history: new CommandHistory() };
}

test('append and undo', () => {
  const { editor, history } = setup();
  history.execute(new AppendCommand(editor, 'Hello'));
  history.execute(new AppendCommand(editor, ' World'));
  assert.equal(editor.text, 'Hello World');
  history.undo();
  assert.equal(editor.text, 'Hello');
});

test('delete and undo restore exactly the removed text', () => {
  const { editor, history } = setup();
  history.execute(new AppendCommand(editor, 'abc'));
  history.execute(new DeleteCommand(editor, 10));
  assert.equal(editor.text, '');
  history.undo();
  assert.equal(editor.text, 'abc');
});

test('redo re-applies the undone command', () => {
  const { editor, history } = setup();
  history.execute(new AppendCommand(editor, 'ab'));
  history.undo();
  assert.equal(history.redo(), true);
  assert.equal(editor.text, 'ab');
});

test('undo/redo on empty history is a no-op', () => {
  const { editor, history } = setup();
  assert.equal(history.undo(), false);
  assert.equal(history.redo(), false);
  assert.equal(editor.text, '');
  assert.equal(history.canUndo, false);
});

test('a new command clears the redo stack', () => {
  const { editor, history } = setup();
  history.execute(new AppendCommand(editor, 'x'));
  history.undo();
  assert.equal(history.canRedo, true);
  history.execute(new AppendCommand(editor, 'y'));
  assert.equal(history.canRedo, false);
  assert.equal(history.redo(), false);
  assert.equal(editor.text, 'y');
});

test('a command that throws is not recorded', () => {
  const { history } = setup();
  history.execute(new AppendCommand(new TextEditor(), 'a'));
  history.undo();
  assert.throws(() => history.execute({ execute() { throw new Error('nope'); }, undo() {} }));
  assert.equal(history.canUndo, false);
  assert.equal(history.canRedo, true, 'redo kept because nothing new happened');
});

test('negative delete count is rejected', () => {
  assert.throws(() => new DeleteCommand(new TextEditor(), -1), RangeError);
});
