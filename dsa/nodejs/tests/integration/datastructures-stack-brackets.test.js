// Integration 4c: the tutorial stack used as the classic balanced-brackets checker.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { Stack } from '../../datastructures/stack/stack.js';

/**
 * True if every bracket in `text` is closed by the matching bracket in LIFO order.
 * @param {string} text
 * @returns {boolean}
 */
function balanced(text) {
  const pairs = { ')': '(', ']': '[', '}': '{' };
  const stack = new Stack();
  for (const ch of text) {
    if ('([{'.includes(ch)) stack.push(ch);
    else if (ch in pairs) {
      if (stack.isEmpty() || stack.pop() !== pairs[ch]) return false;
    }
  }
  return stack.isEmpty();
}

describe('stack as a bracket checker', () => {
  it('checks balanced brackets with the stack', () => {
    assert.equal(balanced('{[()()]}'), true);
    assert.equal(balanced('([)]'), false);
    assert.equal(balanced('(('), false);
  });
});
