// Unit tests for datastructures/stack: Stack in isolation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { Stack } from '../../../../datastructures/stack/stack.js';
import { EmptyCollectionError } from '../../../../datastructures/errors.js';

describe('Stack', () => {
  it('is empty when created', () => {
    const s = new Stack();
    assert.equal(s.isEmpty(), true);
    assert.equal(s.size(), 0);
  });

  it('returns values in LIFO order', () => {
    const s = new Stack();
    [1, 2, 3].forEach((x) => s.push(x));
    assert.equal(s.peek(), 3);
    assert.equal(s.pop(), 3);
    assert.equal(s.pop(), 2);
    assert.equal(s.size(), 1);
    assert.equal(s.isEmpty(), false);
  });

  it('peek does not remove', () => {
    const s = new Stack();
    s.push('a');
    s.peek();
    assert.equal(s.size(), 1);
  });

  it('throws on pop/peek of an empty stack', () => {
    const s = new Stack();
    assert.throws(() => s.pop(), EmptyCollectionError);
    assert.throws(() => s.peek(), EmptyCollectionError);
  });

  it('can store undefined and still tell it apart from empty', () => {
    const s = new Stack();
    s.push(undefined);
    assert.equal(s.isEmpty(), false);
    assert.equal(s.pop(), undefined);
    assert.throws(() => s.pop(), EmptyCollectionError);
  });
});
