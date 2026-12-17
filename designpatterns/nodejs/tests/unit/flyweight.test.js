// Unit tests: structural/flyweight
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Forest, InvalidTreeTypeError, TreeFactory } from '../../structural/flyweight/forest.js';

test('the factory returns the same object for the same fields', () => {
  const factory = new TreeFactory();
  const first = factory.getTreeType('Oak', 'green', 'rough');
  assert.equal(factory.getTreeType('Oak', 'green', 'rough'), first);
  assert.notEqual(factory.getTreeType('Oak', 'green', 'smooth'), first);
  assert.equal(factory.typeCount(), 2);
});

test('a tree type is frozen', () => {
  const oak = new TreeFactory().getTreeType('Oak', 'green', 'rough');
  // ES modules are strict mode, so writing to a frozen object throws.
  assert.throws(() => {
    oak.color = 'red';
  }, TypeError);
});

test('trees keep only position and a reference', () => {
  const forest = new Forest();
  const a = forest.plantTree(1, 2, 'Oak', 'green', 'rough');
  const b = forest.plantTree(-3, 0, 'Oak', 'green', 'rough');
  assert.equal(a.type, b.type);
  assert.deepEqual(Object.keys(a), ['x', 'y', 'type']);
  assert.deepEqual(forest.draw(), ['Oak [green, rough] at (1, 2)', 'Oak [green, rough] at (-3, 0)']);
});

test('blank fields are rejected before caching', () => {
  for (const fields of [['', 'green', 'rough'], ['Oak', ' ', 'rough'], ['Oak', 'green', '']]) {
    const forest = new Forest();
    assert.throws(() => forest.plantTree(0, 0, ...fields), InvalidTreeTypeError);
    assert.deepEqual([forest.treeCount(), forest.typeCount()], [0, 0]);
  }
});

test('memory estimate model', () => {
  const forest = new Forest();
  assert.deepEqual(forest.memoryEstimate(), { withFlyweight: 0, withoutFlyweight: 0, saved: 0 });
  for (let i = 0; i < 5; i++) forest.plantTree(i, i, 'Oak', 'green', 'rough'); // 13 intrinsic bytes
  assert.deepEqual(forest.memoryEstimate(), { withFlyweight: 5 * 24 + 13, withoutFlyweight: 5 * (16 + 13), saved: 12 });
});

test('forests can share one factory', () => {
  const factory = new TreeFactory();
  const north = new Forest(factory);
  const south = new Forest(factory);
  north.plantTree(0, 0, 'Pine', 'green', 'needles');
  south.plantTree(5, 5, 'Pine', 'green', 'needles');
  assert.equal(north.factory, south.factory);
  assert.equal(factory.typeCount(), 1);
  assert.deepEqual([north.typeCount(), south.typeCount()], [1, 1]);
});
