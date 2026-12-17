// Unit tests: structural/composite
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  Directory,
  File,
  InvalidNodeError,
  NotADirectoryError,
  TreeError,
} from '../../structural/composite/file-system.js';

function sampleTree() {
  const root = new Directory('root');
  const docs = new Directory('docs');
  docs.add(new File('a.txt', 40));
  docs.add(new File('b.md', 60));
  root.add(docs);
  root.add(new File('c.txt', 5));
  root.add(new Directory('empty'));
  return root;
}

test('file and directory share the interface', () => {
  const nodes = [new File('x.txt', 3), sampleTree()];
  assert.deepEqual(nodes.map((n) => n.size()), [3, 105]);
  assert.deepEqual(nodes.map((n) => n.fileCount()), [1, 3]);
  assert.deepEqual(nodes.map((n) => n.isDirectory()), [false, true]);
});

test('an empty directory has size zero', () => {
  assert.equal(new Directory('empty').size(), 0);
  assert.deepEqual(new Directory('empty').listing(), ['empty/ (0 B)']);
});

test('the listing is sorted ordinally and indented', () => {
  const root = new Directory('p');
  for (const name of ['src', 'Build', 'README', 'app.bin']) root.add(new File(name, 1));
  assert.deepEqual(root.listing(), ['p/ (4 B)', '  Build (1 B)', '  README (1 B)', '  app.bin (1 B)', '  src (1 B)']);
  assert.deepEqual(root.children().map((c) => c.name), ['Build', 'README', 'app.bin', 'src']);
});

test('findByExtension uses the last dot', () => {
  const root = new Directory('home');
  for (const name of ['todo.txt', 'notes.txt.bak', '.txt', 'Makefile', 'TODO.TXT']) root.add(new File(name, 1));
  assert.deepEqual(root.findByExtension('txt'), ['home/todo.txt']);
  assert.deepEqual(root.findByExtension('bak'), ['home/notes.txt.bak']);
  assert.deepEqual(new File('a.txt', 1).findByExtension('txt'), ['a.txt']);
});

test('adding to a file is an error', () => {
  assert.throws(() => new File('a.txt', 1).add(new File('b.txt', 1)), NotADirectoryError);
});

test('a directory cannot contain itself', () => {
  const [a, b, c] = ['a', 'b', 'c'].map((n) => new Directory(n));
  assert.throws(() => a.add(a), TreeError);
  a.add(b);
  b.add(c);
  assert.throws(() => b.add(a), TreeError);
  assert.throws(() => c.add(a), TreeError);
  assert.deepEqual(a.listing(), ['a/ (0 B)', '  b/ (0 B)', '    c/ (0 B)']);
  assert.equal(a.contains(c), true);
  assert.equal(c.contains(a), false);
});

test('a node has one parent and names are unique', () => {
  const x = new Directory('x');
  const y = new Directory('y');
  const f = new File('f.txt', 10);
  x.add(f);
  assert.equal(f.hasParent(), true);
  assert.throws(() => y.add(f), TreeError);
  assert.throws(() => x.add(new File('f.txt', 99)), TreeError);
  assert.deepEqual([x.size(), y.size()], [10, 0]);
});

test('invalid names and sizes', () => {
  assert.throws(() => new File('', 1), InvalidNodeError);
  assert.throws(() => new File('  ', 1), InvalidNodeError);
  assert.throws(() => new Directory('a/b'), InvalidNodeError);
  assert.throws(() => new File('ok.txt', -1), InvalidNodeError);
  assert.throws(() => new File('ok.txt', 1.5), InvalidNodeError);
});

test('children() is a copy', () => {
  const root = sampleTree();
  root.children().length = 0;
  assert.equal(root.fileCount(), 3);
});
