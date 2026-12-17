// Regression: fixtures/regression/flyweight.json, plus named bugs.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import { COORDINATE_BYTES, Forest, InvalidTreeTypeError, REFERENCE_BYTES } from '../../structural/flyweight/forest.js';

const fixture = loadFixture('flyweight');

/** Replays a script on one fresh forest. */
function run(ops) {
  const forest = new Forest();
  return ops.map(([kind, ...args]) => {
    switch (kind) {
      case 'plant':
        try {
          forest.plantTree(...args);
          return null;
        } catch (err) {
          if (err instanceof InvalidTreeTypeError) return ERROR;
          throw err;
        }
      case 'tree_count':
        return forest.treeCount();
      case 'type_count':
        return forest.typeCount();
      case 'draw':
        return forest.draw();
      case 'memory': {
        const m = forest.memoryEstimate();
        return [m.withFlyweight, m.withoutFlyweight, m.saved];
      }
      default:
        throw new Error(`unknown op ${kind}`);
    }
  });
}

test('flyweight: cost model constants match the fixture', () => {
  assert.deepEqual([COORDINATE_BYTES, REFERENCE_BYTES], [fixture.coordinate_bytes, fixture.reference_bytes]);
});

for (const c of fixture.cases) {
  test(`flyweight: ${c.name}`, () => {
    assert.deepEqual(run(c.ops), c.expected);
  });
}

test('bug: a cache key of name + color + texture merged ("ab","c","d") with ("a","bc","d")', () => {
  const forest = new Forest();
  forest.plantTree(0, 0, 'ab', 'c', 'd');
  forest.plantTree(0, 0, 'a', 'bc', 'd');
  assert.equal(forest.typeCount(), 2);
  assert.equal(forest.draw()[1], 'a [bc, d] at (0, 0)');
});

test('bug: creating the TreeType before validating left a half-made type in the cache', () => {
  const forest = new Forest();
  assert.throws(() => forest.plantTree(0, 0, 'Oak', 'green', ' '), InvalidTreeTypeError);
  assert.equal(forest.typeCount(), 0);
});
