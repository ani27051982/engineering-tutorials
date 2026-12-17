// Regression: replays fixtures/regression/datastructures/string.json.
// "builder" is an operation script; every other key is a function case.
//
// Author: Animesh Kumar Dubey
import { describeFunctionCases, describeKeyedOpScripts } from './support/datastructures-ds-fixtures.js';
import { StringBuilder } from '../../datastructures/string/string-builder.js';
import {
  isAnagram,
  longestCommonPrefix,
  reverseWords,
  rleDecode,
  rleEncode,
} from '../../datastructures/string/string-functions.js';

const FILE = 'datastructures/string.json';

describeKeyedOpScripts(FILE, 'builder', () => new StringBuilder());
describeFunctionCases(FILE, 'reverse_words', ({ s }) => reverseWords(s));
describeFunctionCases(FILE, 'is_anagram', ({ a, b }) => isAnagram(a, b));
describeFunctionCases(FILE, 'rle_encode', ({ s }) => rleEncode(s));
describeFunctionCases(FILE, 'rle_decode', ({ s }) => rleDecode(s));
describeFunctionCases(FILE, 'longest_common_prefix', ({ strings }) => longestCommonPrefix(strings));
