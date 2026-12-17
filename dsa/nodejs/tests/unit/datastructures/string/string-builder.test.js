// Unit tests for datastructures/string: StringBuilder in isolation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { StringBuilder, INITIAL_STRING_BUILDER_CAPACITY } from '../../../../datastructures/string/string-builder.js';

describe('StringBuilder', () => {
  it('starts empty with capacity 16', () => {
    const builder = new StringBuilder();
    assert.equal(INITIAL_STRING_BUILDER_CAPACITY, 16);
    assert.equal(builder.length(), 0);
    assert.equal(builder.capacity(), 16);
    assert.equal(builder.toString(), '');
    assert.equal(`${builder}`, '');
  });

  it('append doubles the capacity repeatedly until the text fits', () => {
    const builder = new StringBuilder();
    builder.append('a'.repeat(16));
    assert.equal(builder.capacity(), 16);
    builder.append('b');
    assert.equal(builder.capacity(), 32);
    builder.append('c'.repeat(100)); // 117 needs 128
    assert.equal(builder.capacity(), 128);
    assert.equal(builder.length(), 117);
    builder.append('');
    assert.equal(builder.length(), 117);
  });

  it('insert at the start, middle and end', () => {
    const builder = new StringBuilder();
    builder.append('ace');
    builder.insert(1, 'b');
    builder.insert(3, 'd');
    builder.insert(5, 'f');
    builder.insert(0, '>');
    assert.equal(builder.toString(), '>abcdef');
    assert.throws(() => builder.insert(-1, 'x'), RangeError);
    assert.throws(() => builder.insert(8, 'x'), RangeError);
    assert.equal(builder.toString(), '>abcdef');
  });

  it('delete removes a half-open range', () => {
    const builder = new StringBuilder();
    builder.append('0123456789');
    builder.delete(2, 5);
    assert.equal(builder.toString(), '0156789');
    builder.delete(3, 3); // empty range: no-op
    builder.delete(5, 7); // up to the end
    assert.equal(builder.toString(), '01567');
    for (const [s, e] of [[-1, 2], [3, 2], [0, 6]]) assert.throws(() => builder.delete(s, e), RangeError);
    assert.equal(builder.toString(), '01567');
  });

  it('charAt, reverse and clear (which keeps the capacity)', () => {
    const builder = new StringBuilder();
    builder.append('x'.repeat(20));
    builder.clear();
    builder.append('hello');
    assert.equal(builder.charAt(1), 'e');
    assert.throws(() => builder.charAt(5), RangeError);
    assert.throws(() => builder.charAt(-1), RangeError);
    builder.reverse();
    assert.equal(builder.toString(), 'olleh');
    builder.clear();
    assert.equal(builder.length(), 0);
    assert.equal(builder.capacity(), 32);
  });

  it('only strings can be added', () => {
    const builder = new StringBuilder();
    assert.throws(() => builder.append(12), TypeError);
  });
});
