// Named regression tests for the string lesson (contract section 12).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { StringBuilder } from '../../datastructures/string/string-builder.js';
import { reverseWords, rleDecode, rleEncode } from '../../datastructures/string/string-functions.js';

describe('DS string: known bugs', () => {
  it('string_builder_insert_triggers_growth', () => {
    // Broken version: only append() checks the capacity; insert writes past the buffer.
    const builder = new StringBuilder();
    builder.append('abcdefghijklmno'); // 15 of 16
    builder.insert(3, 'XYZ'); // 18 > 16: must grow to 32
    assert.equal(builder.capacity(), 32);
    assert.equal(builder.toString(), 'abcXYZdefghijklmno');
    builder.insert(0, 'x'.repeat(40)); // 58: doubles twice, to 64
    assert.equal(builder.capacity(), 64);
    assert.equal(builder.length(), 58);
  });

  it('rle_encode_writes_count_one', () => {
    // Broken version: skips counts of 1 ("3ab2c"), which the decoder cannot read back.
    assert.equal(rleEncode('aaabcc'), '3a1b2c');
    assert.equal(rleDecode(rleEncode('abc')), 'abc');
  });

  it('rle_decode_multi_digit_counts', () => {
    // Broken version: reads one digit per run, so "12a" becomes "1" + "2a".
    assert.equal(rleDecode('12a'), 'a'.repeat(12));
    assert.equal(rleEncode('b'.repeat(105)), '105b');
    assert.equal(rleDecode('105b1c'), `${'b'.repeat(105)}c`);
  });

  it('reverse_words_collapses_multiple_spaces', () => {
    // Broken version: split(' ') keeps the empty strings, giving "blue  is sky   the ".
    assert.equal(reverseWords('  the sky   is  blue '), 'blue is sky the');
    assert.equal(reverseWords('    '), '');
  });
});
