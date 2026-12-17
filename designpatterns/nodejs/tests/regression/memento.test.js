// Regression: fixtures/regression/memento.json (expected[i] = result of ops[i])
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture, ERROR } from '../helpers/fixtures.js';
import { Editor, History, EmptyHistoryError } from '../../behavioral/memento/editor-memento.js';

for (const c of loadFixture('memento').cases) {
  test(`memento: ${c.name}`, () => {
    const editor = new Editor();
    const history = new History(c.max_history);
    const actual = c.ops.map(([op, arg]) => {
      try {
        switch (op) {
          case 'type': editor.type(arg); return null;
          case 'move': editor.moveTo(arg); return null;
          case 'backspace': editor.backspace(arg); return null;
          case 'save': history.push(editor.save()); return history.size();
          case 'undo': editor.restore(history.pop()); return null;
          case 'text': return editor.text();
          case 'cursor': return editor.cursor();
          case 'history_size': return history.size();
          default: throw new Error(`unknown op ${op}`);
        }
      } catch (err) {
        if (err instanceof RangeError || err instanceof EmptyHistoryError) return ERROR;
        throw err;
      }
    });
    assert.deepEqual(actual, c.expected);
  });
}
