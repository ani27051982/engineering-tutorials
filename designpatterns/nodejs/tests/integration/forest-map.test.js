// Integration: Flyweight + Composite.
//
// Two regions are forests that share one TreeFactory, so a type used in both
// exists once. The map is exported as a file tree: one directory per region
// and one file per tree, sized by the length of its drawn line.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Directory, File } from '../../structural/composite/file-system.js';
import { Forest, TreeFactory } from '../../structural/flyweight/forest.js';

function exportRegion(name, forest) {
  const region = new Directory(name);
  forest.draw().forEach((line, i) => region.add(new File(`tree-${i}.txt`, line.length)));
  return region;
}

test('regions share tree types and export as a tree', () => {
  const factory = new TreeFactory();
  const north = new Forest(factory);
  const south = new Forest(factory);
  for (let x = 0; x < 3; x++) north.plantTree(x, 0, 'Pine', 'green', 'needles');
  south.plantTree(0, 9, 'Pine', 'green', 'needles');
  south.plantTree(1, 9, 'Birch', 'white', 'papery');

  assert.equal(factory.typeCount(), 2); // five trees, two shared types
  assert.equal(north.factory.types()[0], south.factory.types()[0]);

  const world = new Directory('world');
  world.add(exportRegion('north', north));
  world.add(exportRegion('south', south));
  const lines = [...north.draw(), ...south.draw()];
  assert.equal(world.size(), lines.reduce((sum, line) => sum + line.length, 0));
  assert.equal(world.fileCount(), 5);
  assert.deepEqual(world.listing().slice(0, 2), ['world/ (155 B)', '  north/ (93 B)']);
  assert.equal(world.findByExtension('txt').at(-1), 'world/south/tree-1.txt');
});
