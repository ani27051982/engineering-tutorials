// Integration: Kosaraju and Tarjan give the same strongly connected components, and both
// match a brute-force "u reaches v and v reaches u" grouping built on the BFS lesson.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { kosaraju } from '../../algorithms/graphordering/kosaraju/kosaraju.js';
import { tarjan } from '../../algorithms/graphordering/tarjan/tarjan.js';
import { bfs } from '../../algorithms/graphtraversal/bfs/bfs.js';
import { normaliseGroups } from '../../algorithms/graphutil/groups.js';
import { mulberry32, randomInt } from '../helpers/random.js';
import { coreRandomEdges } from '../helpers/core-random-graph.js';

describe('Kosaraju and Tarjan agree', () => {
  const random = mulberry32(123);

  it('on random directed multigraphs, and both match mutual reachability', () => {
    for (let round = 0; round < 80; round += 1) {
      const n = randomInt(random, 0, 12);
      const edges = n === 0 ? [] : coreRandomEdges(random, n, randomInt(random, 0, 24), 1, 1);
      const viaKosaraju = kosaraju(n, edges);
      assert.deepEqual(tarjan(n, edges), viaKosaraju);

      const reach = Array.from({ length: n }, (_, s) => new Set(bfs(n, edges, true, s)));
      const placed = new Array(n).fill(false);
      const groups = [];
      for (let u = 0; u < n; u += 1) {
        if (placed[u]) continue;
        const group = [];
        for (let v = 0; v < n; v += 1) {
          if (reach[u].has(v) && reach[v].has(u)) {
            group.push(v);
            placed[v] = true;
          }
        }
        groups.push(group);
      }
      assert.deepEqual(viaKosaraju, normaliseGroups(groups));
    }
  });

  it('on a 1000-vertex cycle with a 1000-vertex tail (deep recursion)', () => {
    const n = 2000;
    const edges = [];
    for (let i = 0; i < 1000; i += 1) edges.push([i, (i + 1) % 1000]);
    for (let i = 1000; i < n - 1; i += 1) edges.push([i, i + 1]);
    edges.push([999, 1000]);
    const expected = [Array.from({ length: 1000 }, (_, i) => i), ...Array.from({ length: 1000 }, (_, i) => [1000 + i])];
    assert.deepEqual(kosaraju(n, edges), expected);
    assert.deepEqual(tarjan(n, edges), expected);
  });
});
