// Unit tests for the barrel files (index.js). They guard the "add a lesson without
// editing a shared file" layout: every topic/category barrel is wired into the root
// index, and no two lessons export the same name (with `export *` a clash silently
// removes the name from the root import, so we fail loudly instead).
// This file discovers folders at run time, so adding a lesson never requires editing it.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { LANGUAGE_ROOT } from '../helpers/fixtures.js';

const DATA_STRUCTURES = [
  'array', 'linkedlist', 'stack', 'queue', 'binarysearchtree', 'hashtable', 'heap', 'binarytree',
  'balancedtree', 'trie', 'graph', 'disjointset', 'rangequery', 'string', 'matrix',
];
const CATEGORIES = [
  'sorting', 'searching', 'graphtraversal', 'shortestpath', 'minimumspanningtree', 'graphordering',
  'dynamicprogramming', 'greedy', 'backtracking', 'divideandconquer', 'twopointers', 'slidingwindow',
  'stringmatching', 'bitmanipulation', 'math',
];

/**
 * @param {string} area `datastructures` or `algorithms`
 * @returns {string[]} sub-folder names, excluding support code
 */
function folders(area) {
  return readdirSync(path.join(LANGUAGE_ROOT, area), { withFileTypes: true })
    .filter((entry) => entry.isDirectory() && entry.name !== 'graphutil')
    .map((entry) => entry.name)
    .sort();
}

/**
 * @param {...string} parts path below the language folder
 * @returns {Promise<Record<string, unknown>>}
 */
const load = (...parts) => import(pathToFileURL(path.join(LANGUAGE_ROOT, ...parts)).href);

describe('barrels', () => {
  it('every catalogue topic and category has a folder with an index.js and a README.md', () => {
    assert.deepEqual(folders('datastructures'), [...DATA_STRUCTURES].sort());
    assert.deepEqual(folders('algorithms'), [...CATEGORIES].sort());
    for (const [area, names] of [['datastructures', DATA_STRUCTURES], ['algorithms', CATEGORIES]]) {
      for (const name of names) {
        assert.ok(existsSync(path.join(LANGUAGE_ROOT, area, name, 'index.js')), `${area}/${name}/index.js`);
        assert.ok(existsSync(path.join(LANGUAGE_ROOT, area, name, 'README.md')), `${area}/${name}/README.md`);
      }
    }
  });

  it('every algorithm folder inside a category has its code, an index.js and a README.md', () => {
    for (const category of CATEGORIES) {
      const dir = path.join(LANGUAGE_ROOT, 'algorithms', category);
      for (const entry of readdirSync(dir, { withFileTypes: true })) {
        if (!entry.isDirectory()) continue;
        const files = readdirSync(path.join(dir, entry.name));
        assert.ok(files.includes('index.js'), `${category}/${entry.name}/index.js`);
        assert.ok(files.includes('README.md'), `${category}/${entry.name}/README.md`);
        assert.ok(files.some((f) => f.endsWith('.js') && f !== 'index.js'), `${category}/${entry.name} has code`);
      }
    }
  });

  it('every export of every topic/category barrel reaches the root index unchanged (no name clash)', async () => {
    const root = await load('index.js');
    /** @type {Map<string, string>} */
    const owner = new Map();
    for (const [area, names] of [['datastructures', DATA_STRUCTURES], ['algorithms', CATEGORIES]]) {
      for (const name of names) {
        const barrel = await load(area, name, 'index.js');
        for (const [exported, value] of Object.entries(barrel)) {
          const where = `${area}/${name}`;
          assert.ok(exported in root, `${exported} from ${where} is missing from the root index (name clash with ${owner.get(exported) ?? '?'})`);
          assert.equal(root[exported], value, `${exported} from ${where} differs in the root index`);
          owner.set(exported, where);
        }
      }
    }
  });
});
