// Unit tests for datastructures/trie: Trie in isolation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { Trie } from '../../../../datastructures/trie/trie.js';

describe('Trie', () => {
  it('an empty trie has only the root and answers false/0/[] everywhere', () => {
    const trie = new Trie();
    assert.equal(trie.size(), 0);
    assert.equal(trie.nodeCount(), 1);
    assert.equal(trie.search('a'), false);
    assert.equal(trie.startsWith(''), false);
    assert.equal(trie.countPrefix(''), 0);
    assert.deepEqual(trie.autocomplete(''), []);
    assert.equal(trie.delete('a'), false);
  });

  it('insert reports new vs existing words; prefixes are not words', () => {
    const trie = new Trie();
    assert.equal(trie.insert('car'), true);
    assert.equal(trie.insert('car'), false);
    assert.equal(trie.search('car'), true);
    assert.equal(trie.search('ca'), false);
    assert.equal(trie.startsWith('ca'), true);
    assert.equal(trie.startsWith('cat'), false);
    assert.equal(trie.size(), 1);
  });

  it('nodeCount is 1 + distinct non-empty prefixes', () => {
    const trie = Trie.from(['to', 'tea', 'ten', 'i', 'in', 'inn']);
    // prefixes: t, to, te, tea, ten, i, in, inn
    assert.equal(trie.nodeCount(), 1 + 8);
  });

  it('countPrefix counts stored words below a prefix', () => {
    const trie = Trie.from(['to', 'tea', 'ten', 'i', 'in', 'inn']);
    assert.equal(trie.countPrefix(''), 6);
    assert.equal(trie.countPrefix('t'), 3);
    assert.equal(trie.countPrefix('te'), 2);
    assert.equal(trie.countPrefix('in'), 2);
    assert.equal(trie.countPrefix('x'), 0);
  });

  it('autocomplete is sorted by character code, prefix word included', () => {
    const trie = Trie.from(['ban', 'b', 'Band', 'banana', 'bandana', 'apple']);
    assert.deepEqual(trie.autocomplete(''), ['Band', 'apple', 'b', 'ban', 'banana', 'bandana']);
    assert.deepEqual(trie.autocomplete('ban'), ['ban', 'banana', 'bandana']);
    assert.deepEqual(trie.autocomplete('banx'), []);
    assert.deepEqual(trie.autocomplete('B'), ['Band']);
  });

  it('delete prunes, keeps shared prefixes and updates counters', () => {
    const trie = Trie.from(['tea', 'ten', 'te']);
    assert.equal(trie.nodeCount(), 5); // t, te, tea, ten
    assert.equal(trie.delete('tea'), true);
    assert.equal(trie.delete('tea'), false);
    assert.equal(trie.nodeCount(), 4);
    assert.equal(trie.delete('te'), true); // still a prefix of "ten"
    assert.equal(trie.nodeCount(), 4);
    assert.equal(trie.countPrefix('te'), 1);
    assert.equal(trie.delete('ten'), true);
    assert.equal(trie.nodeCount(), 1);
    assert.equal(trie.size(), 0);
    assert.equal(trie.startsWith('t'), false);
  });

  it('deleting a missing word or a mere prefix changes nothing', () => {
    const trie = Trie.from(['hello']);
    assert.equal(trie.delete('hell'), false);
    assert.equal(trie.delete('helloo'), false);
    assert.equal(trie.nodeCount(), 6);
    assert.equal(trie.search('hello'), true);
  });

  it('accepts any ASCII characters', () => {
    const trie = Trie.from(['a-b', 'a b', 'A!']);
    assert.deepEqual(trie.autocomplete('a'), ['a b', 'a-b']);
    assert.equal(trie.search('A!'), true);
  });
});
