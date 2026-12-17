// Regression: fixtures/regression/composite.json, plus named bugs.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import {
  Directory,
  File,
  InvalidNodeError,
  NotADirectoryError,
  TreeError,
} from '../../structural/composite/file-system.js';

/** Replays a script; the table maps names to the most recently created node. */
function run(ops) {
  const nodes = new Map();
  return ops.map(([kind, name, arg]) => {
    try {
      switch (kind) {
        case 'dir':
          nodes.set(name, new Directory(name));
          return null;
        case 'file':
          nodes.set(name, new File(name, arg));
          return null;
        case 'add':
          nodes.get(name).add(nodes.get(arg));
          return null;
        case 'size':
          return nodes.get(name).size();
        case 'file_count':
          return nodes.get(name).fileCount();
        case 'find':
          return nodes.get(name).findByExtension(arg);
        case 'listing':
          return nodes.get(name).listing();
        default:
          throw new Error(`unknown op ${kind}`);
      }
    } catch (err) {
      if (err instanceof InvalidNodeError || err instanceof NotADirectoryError || err instanceof TreeError) {
        return ERROR;
      }
      throw err;
    }
  });
}

for (const c of loadFixture('composite').cases) {
  test(`composite: ${c.name}`, () => {
    assert.deepEqual(run(c.ops), c.expected);
  });
}

test('bug: name.includes(".txt") matched notes.txt.bak as a text file', () => {
  const root = new Directory('r');
  root.add(new File('notes.txt.bak', 1));
  root.add(new File('archive.tar.gz', 1));
  assert.deepEqual(root.findByExtension('txt'), []);
  assert.deepEqual(root.findByExtension('tar'), []);
});

test('bug: checking only child === this let c.add(a) close a cycle and overflow the stack', () => {
  const [a, b, c] = ['a', 'b', 'c'].map((n) => new Directory(n));
  a.add(b);
  b.add(c);
  assert.throws(() => c.add(a), TreeError);
  assert.equal(a.size(), 0);
});

test('bug: localeCompare or insertion order made listings differ between machines', () => {
  const root = new Directory('r');
  for (const name of ['b', 'B', 'a', 'A']) root.add(new File(name, 0));
  assert.deepEqual(root.listing(), ['r/ (0 B)', '  A (0 B)', '  B (0 B)', '  a (0 B)', '  b (0 B)']);
});
