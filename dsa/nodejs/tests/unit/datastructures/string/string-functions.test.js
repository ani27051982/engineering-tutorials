// Unit tests for datastructures/string/string-functions.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  isAnagram,
  longestCommonPrefix,
  reverseWords,
  rleDecode,
  rleEncode,
} from '../../../../datastructures/string/string-functions.js';
import { mulberry32, randomInt } from '../../../helpers/random.js';

describe('reverseWords', () => {
  it('reverses words and normalises spaces', () => {
    assert.equal(reverseWords('the sky is blue'), 'blue is sky the');
    assert.equal(reverseWords('  hello world  '), 'world hello');
    assert.equal(reverseWords('a'), 'a');
    assert.equal(reverseWords(''), '');
    assert.equal(reverseWords('   '), '');
  });

  it('only the space character separates words', () => {
    assert.equal(reverseWords('a\tb c'), 'c a\tb');
  });
});

describe('isAnagram', () => {
  it('compares character multisets', () => {
    assert.equal(isAnagram('listen', 'silent'), true);
    assert.equal(isAnagram('', ''), true);
    assert.equal(isAnagram('aab', 'abb'), false);
    assert.equal(isAnagram('abc', 'abcd'), false);
  });

  it('is case-sensitive and counts spaces and punctuation', () => {
    assert.equal(isAnagram('Listen', 'silent'), false);
    assert.equal(isAnagram('dormitory', 'dirty room'), false);
    assert.equal(isAnagram('a b!', '!b a'), true);
  });
});

describe('rleEncode / rleDecode', () => {
  it('encodes every run with its count, 1 included', () => {
    assert.equal(rleEncode(''), '');
    assert.equal(rleEncode('a'), '1a');
    assert.equal(rleEncode('aaabcc'), '3a1b2c');
    assert.equal(rleEncode('a'.repeat(12)), '12a');
    assert.equal(rleEncode('aAa'), '1a1A1a');
  });

  it('refuses to encode digits', () => {
    assert.throws(() => rleEncode('a1'), RangeError);
  });

  it('decodes multi-digit counts and adjacent equal runs', () => {
    assert.equal(rleDecode(''), '');
    assert.equal(rleDecode('3a1b2c'), 'aaabcc');
    assert.equal(rleDecode('10x'), 'x'.repeat(10));
    assert.equal(rleDecode('2a1a'), 'aaa');
    assert.equal(rleDecode('2 1!'), '  !');
  });

  it('rejects malformed input', () => {
    for (const bad of ['a', '0a', '03a', '3a2', '3', '1a0b']) assert.throws(() => rleDecode(bad), RangeError, bad);
  });

  it('decode(encode(s)) === s on seeded random strings', () => {
    const random = mulberry32(5);
    for (let round = 0; round < 50; round += 1) {
      const s = Array.from({ length: randomInt(random, 0, 30) }, () => 'ab '[randomInt(random, 0, 2)]).join('');
      assert.equal(rleDecode(rleEncode(s)), s);
    }
  });
});

describe('longestCommonPrefix', () => {
  it('finds the shared prefix', () => {
    assert.equal(longestCommonPrefix(['flower', 'flow', 'flight']), 'fl');
    assert.equal(longestCommonPrefix(['dog', 'racecar', 'car']), '');
    assert.equal(longestCommonPrefix(['same', 'same']), 'same');
    assert.equal(longestCommonPrefix(['only']), 'only');
    assert.equal(longestCommonPrefix(['abc', '']), '');
  });

  it('is "" for no strings and case-sensitive', () => {
    assert.equal(longestCommonPrefix([]), '');
    assert.equal(longestCommonPrefix(['Apple', 'apple']), '');
  });
});
