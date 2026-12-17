// DS integration: trie autocomplete equals filtering a sorted word list by prefix,
// and countPrefix equals the length of that filtered list, through inserts and deletes.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { Trie } from '../../datastructures/trie/trie.js';
import { mergeSort } from '../../algorithms/sorting/mergesort/merge-sort.js';
import { mulberry32, randomInt } from '../helpers/random.js';

/** Code-unit order, the order autocomplete promises ("Band" < "b"). */
const byCode = (a, b) => (a < b ? -1 : a > b ? 1 : 0);

describe('DS trie + sorted list filter', () => {
  const random = mulberry32(77);
  const alphabet = 'abAB';
  const randomWord = () =>
    Array.from({ length: randomInt(random, 0, 5) }, () => alphabet[randomInt(random, 0, alphabet.length - 1)]).join('');

  it('autocomplete(p) == sorted(words).filter(startsWith p) for every prefix of every word', () => {
    const trie = new Trie();
    const words = new Set();
    for (let step = 0; step < 400; step += 1) {
      const word = randomWord();
      if (random() < 0.7) {
        assert.equal(trie.insert(word), !words.has(word));
        words.add(word);
      } else {
        assert.equal(trie.delete(word), words.delete(word));
      }
      if (step % 40 !== 0) continue;
      const sorted = mergeSort([...words], byCode);
      const prefixes = new Set(['', 'a', 'B', 'zz']);
      for (const w of words) for (let k = 0; k <= w.length; k += 1) prefixes.add(w.slice(0, k));
      for (const prefix of prefixes) {
        const expected = sorted.filter((w) => w.startsWith(prefix));
        assert.deepEqual(trie.autocomplete(prefix), expected, `prefix ${JSON.stringify(prefix)}`);
        assert.equal(trie.countPrefix(prefix), expected.length);
        assert.equal(trie.startsWith(prefix), expected.length > 0);
      }
      assert.equal(trie.size(), words.size);
      // nodeCount = 1 + distinct non-empty prefixes of the stored words
      const nonEmptyPrefixes = new Set();
      for (const w of words) for (let k = 1; k <= w.length; k += 1) nonEmptyPrefixes.add(w.slice(0, k));
      assert.equal(trie.nodeCount(), 1 + nonEmptyPrefixes.size);
    }
  });
});
