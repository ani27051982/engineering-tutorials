// Regression: fixtures/regression/command.json (expected[i] = text after ops[i])
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { TextEditor, AppendCommand, DeleteCommand, CommandHistory } from '../../behavioral/command/text-editor.js';

for (const c of loadFixture('command').cases) {
  test(`command: ${c.name}`, () => {
    const editor = new TextEditor();
    const history = new CommandHistory();
    const actual = c.ops.map(([op, arg]) => {
      if (op === 'append') history.execute(new AppendCommand(editor, arg));
      else if (op === 'delete') history.execute(new DeleteCommand(editor, arg));
      else if (op === 'undo') history.undo();
      else if (op === 'redo') history.redo();
      else throw new Error(`unknown op ${op}`);
      return editor.text;
    });
    assert.deepEqual(actual, c.expected);
  });
}
