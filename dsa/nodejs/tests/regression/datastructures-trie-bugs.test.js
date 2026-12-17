// Named regression tests for the trie (contract section 8).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { Trie } from '../../datastructures/trie/trie.js';

describe('DS trie: known bugs', () => {
  it('trie_delete_prunes_dead_branches', () => {
    // Broken version: delete only clears the word flag, so "appl" still "exists".
    const trie = Trie.from(['app', 'apply']);
    const nodesBefore = trie.nodeCount();
    assert.equal(trie.delete('apply'), true);
    assert.equal(trie.startsWith('appl'), false);
    assert.equal(trie.nodeCount(), nodesBefore - 2);
    assert.deepEqual(trie.autocomplete('ap'), ['app']);
  });

  it('trie_delete_prefix_word_keeps_longer_words', () => {
    // Broken version: pruning from the deleted word's node removes the whole branch.
    const trie = Trie.from(['an', 'ant']);
    assert.equal(trie.delete('an'), true);
    assert.equal(trie.search('ant'), true);
    assert.equal(trie.search('an'), false);
    assert.equal(trie.startsWith('an'), true);
    assert.equal(trie.nodeCount(), 4);
  });

  it('trie_empty_string_word', () => {
    // Broken version: the root can never be a word, or "" is treated as "always present".
    const trie = new Trie();
    assert.equal(trie.startsWith(''), false);
    assert.equal(trie.search(''), false);
    assert.equal(trie.insert(''), true);
    assert.equal(trie.insert(''), false);
    assert.equal(trie.search(''), true);
    assert.equal(trie.nodeCount(), 1);
    assert.deepEqual(trie.autocomplete(''), ['']);
    assert.equal(trie.delete(''), true);
    assert.equal(trie.size(), 0);
    assert.equal(trie.nodeCount(), 1, 'the root is never removed');
  });
});
